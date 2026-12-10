package repomonitor;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.MalformedInputException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Reads a package.json and finds the GitHub repository behind each npm dependency. */
final class NpmRegistry {

    /** One direct dependency. spec is the version as written, e.g. "^4.18.0" or "github:o/r". */
    record Dependency(String name, String spec, boolean dev) {}

    /** A dependency with no GitHub repository to check, and why. */
    record Unmapped(Dependency dependency, String reason) {}

    /** repos: GitHub repo to the packages that come from it, in file order. */
    record Mapping(Map<String, List<Dependency>> repos, List<Unmapped> unmapped) {
        int packageCount() {
            return repos.values().stream().mapToInt(List::size).sum() + unmapped.size();
        }

        /** "express", or "@babel/core, @babel/parser (dev)" when every package of the repo is a dev dependency. */
        String label(String repo) {
            List<Dependency> deps = repos.get(repo);
            if (deps == null) return "";
            String names = String.join(", ", deps.stream().map(Dependency::name).toList());
            return deps.stream().allMatch(Dependency::dev) ? names + " (dev)" : names;
        }
    }

    static final String NON_REGISTRY = "local or non-registry dependency";
    private static final int PARALLEL = 8;

    private final String base;
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    NpmRegistry() {
        this("https://registry.npmjs.org");
    }

    /** For tests: a fake registry at base (for example http://127.0.0.1:1234). */
    NpmRegistry(String base) {
        this.base = base;
    }

    /**
     * Finds the GitHub repository of each dependency. GitHub specs ("github:o/r", "o/r#v1") need no lookup;
     * the rest are looked up in the npm registry, several at a time. A failed lookup only affects its package.
     */
    Mapping map(List<Dependency> deps) throws InterruptedException {
        ExecutorService pool = Executors.newFixedThreadPool(PARALLEL);
        try {
            List<Callable<String[]>> jobs = new ArrayList<>();
            for (Dependency d : deps) jobs.add(() -> resolve(d));
            List<Future<String[]>> done = pool.invokeAll(jobs);
            Map<String, List<Dependency>> repos = new LinkedHashMap<>();
            List<Unmapped> unmapped = new ArrayList<>();
            for (int i = 0; i < deps.size(); i++) {
                String[] r;
                try {
                    r = done.get(i).get();
                } catch (ExecutionException e) {
                    r = new String[] {null, "npm registry error: " + e.getCause()};
                }
                if (r[0] != null) repos.computeIfAbsent(r[0], k -> new ArrayList<>()).add(deps.get(i));
                else unmapped.add(new Unmapped(deps.get(i), r[1]));
            }
            return new Mapping(repos, unmapped);
        } finally {
            pool.shutdownNow();
        }
    }

    /** {repo, null} or {null, reason}. */
    private String[] resolve(Dependency d) {
        String spec = d.spec().strip();
        String name = d.name();
        if (spec.startsWith("npm:")) {
            String aliased = spec.substring(4);
            int at = aliased.lastIndexOf('@');
            name = at > 0 ? aliased.substring(0, at) : aliased;
        } else if (spec.contains("/") || spec.contains(":")) {   // version ranges never contain these
            String repo = repoFromUrl(spec);
            return repo != null ? new String[] {repo, null} : new String[] {null, NON_REGISTRY};
        }
        return lookUp(name);
    }

    private String[] lookUp(String name) {
        URI uri;
        try {
            uri = URI.create(base + "/" + name.replace("/", "%2F") + "/latest");
        } catch (IllegalArgumentException e) {   // spaces and other characters npm never allows in a name
            return new String[] {null, "not a valid npm package name"};
        }
        HttpRequest request = HttpRequest.newBuilder(uri)
                .timeout(Duration.ofSeconds(20))
                .header("Accept", "application/json")
                .build();
        HttpResponse<String> response;
        try {
            response = http.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (IOException e) {
            String why = e.getMessage() == null || e.getMessage().isBlank() ? e.getClass().getSimpleName() : e.getMessage();
            return new String[] {null, "npm registry error: " + why};
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new String[] {null, "npm registry error: interrupted"};
        }
        if (response.statusCode() == 404) return new String[] {null, "not found on npm"};
        if (response.statusCode() != 200) return new String[] {null, "npm registry error: " + response.statusCode()};
        Object body;
        try {
            body = Json.parse(response.body());
        } catch (RuntimeException e) {
            return new String[] {null, "npm registry error: unreadable answer"};
        }
        Object repository = Json.at(body, "repository");
        String url = repository instanceof Map<?, ?> ? Json.str(repository, "url") : repository == null ? "" : repository.toString();
        if (url.isBlank()) return new String[] {null, "no repository listed"};
        String repo = repoFromUrl(url);
        return repo != null ? new String[] {repo, null} : new String[] {null, "repository not on GitHub: " + hostOf(url)};
    }

    /**
     * The packages in "dependencies" and then "devDependencies", in file order. A package listed in
     * both counts once, as a normal dependency. Throws IllegalArgumentException if the text is not a
     * JSON object.
     */
    static List<Dependency> parse(String packageJsonText) {
        String text = packageJsonText.startsWith("﻿") ? packageJsonText.substring(1) : packageJsonText;
        Object root;
        try {
            root = Json.parse(text);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("Not a valid package.json: " + e.getMessage());
        }
        if (!(root instanceof Map<?, ?>)) {
            throw new IllegalArgumentException("Not a valid package.json: it should be a JSON object");
        }
        Map<String, Dependency> byName = new LinkedHashMap<>();
        for (String section : List.of("dependencies", "devDependencies")) {
            if (!(Json.at(root, section) instanceof Map<?, ?> deps)) continue;
            boolean dev = section.equals("devDependencies");
            for (Map.Entry<?, ?> e : deps.entrySet()) {
                String name = String.valueOf(e.getKey());
                byName.putIfAbsent(name, new Dependency(name, String.valueOf(e.getValue()), dev));
            }
        }
        return new ArrayList<>(byName.values());
    }

    /** parse() on a file, with a clear message for one saved in another encoding (e.g. Notepad's "Unicode"). */
    static List<Dependency> read(Path file) throws IOException {
        try {
            return parse(Files.readString(file, StandardCharsets.UTF_8));
        } catch (MalformedInputException e) {
            throw new IllegalArgumentException("Not a valid package.json: it isn't UTF-8 text (save it as UTF-8)");
        }
    }

    private static final Pattern WITH_SCHEME = Pattern.compile("^[a-z][a-z0-9+.-]*://(?:[^/@]*@)?([^/:]+)(?::\\d+)?(.*)$",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern SCP_LIKE = Pattern.compile("^[^/@:\\s]+@([^/:]+):(.*)$");

    /** {host, path} for URL and scp-style forms ("git@host:o/r"), or null. */
    private static String[] split(String repository) {
        String s = repository.strip();
        if (s.startsWith("git+")) s = s.substring(4);
        s = s.replaceFirst("[#?].*$", "");   // drop #ref / #readme and ?query
        Matcher m = WITH_SCHEME.matcher(s);
        if (!m.matches()) m = SCP_LIKE.matcher(s);
        if (!m.matches()) return null;
        String host = m.group(1).toLowerCase(Locale.ROOT);
        if (host.startsWith("www.")) host = host.substring(4);
        return new String[] {host, m.group(2)};
    }

    /**
     * "owner/name" for a GitHub repository in any form npm uses (git+https://, git://, git@github.com:,
     * github:o/r, the o/r shorthand, links into a subfolder), or null if it is not on GitHub.
     */
    static String repoFromUrl(String repository) {
        String host;
        String path;
        String s = repository.strip();
        String[] parts = split(s);
        if (parts != null) {
            host = parts[0];
            path = parts[1];
        } else if (s.startsWith("github:")) {
            host = "github.com";
            path = s.substring("github:".length());
        } else if (!s.contains(":")) {
            host = "github.com";   // npm's "owner/repo" shorthand means GitHub
            path = s.replaceFirst("(?i)^(www\\.)?github\\.com/", "");   // also "github.com/o/r" without a scheme
        } else {
            return null;
        }
        if (!host.equals("github.com")) return null;
        // ":" starts the path in "git+ssh://git@github.com:o/r", a form npm accepts
        String[] segments = path.replaceFirst("[#?].*$", "").replaceFirst("^[:/]+", "").split("/");
        if (segments.length < 2 || segments[0].isEmpty() || segments[1].isEmpty()) return null;
        String name = segments[1].endsWith(".git") ? segments[1].substring(0, segments[1].length() - 4) : segments[1];
        try {
            return GitHubClient.normalizeRepo(segments[0] + "/" + name);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /** The host of a repository URL, for "repository not on GitHub: <host>"; "unknown" if there is none. */
    static String hostOf(String repository) {
        String[] parts = split(repository);
        return parts == null ? "unknown" : parts[0];
    }
}
