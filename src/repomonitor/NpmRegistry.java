package repomonitor;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import repomonitor.Dependencies.Dependency;
import repomonitor.Dependencies.Mapping;
import repomonitor.Dependencies.Resolution;

/** Reads a package.json and finds the GitHub repository behind each npm dependency. */
final class NpmRegistry {

    static final String NON_REGISTRY = "local or non-registry dependency";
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
        return Dependencies.map(deps, List.of(), this::resolve);
    }

    /** Where one npm dependency lives. */
    Resolution resolve(Dependency d) {
        String spec = d.spec().strip();
        String name = d.name();
        if (spec.startsWith("npm:")) {
            String aliased = spec.substring(4);
            int at = aliased.lastIndexOf('@');
            name = at > 0 ? aliased.substring(0, at) : aliased;
        } else if (!spec.startsWith("catalog:") && (spec.contains("/") || spec.contains(":"))) {   // ranges never contain these; a pnpm catalog holds a range
            String repo = repoFromUrl(spec);
            return repo != null ? Resolution.repo(repo) : Resolution.none(NON_REGISTRY);
        }
        return lookUp(name);
    }

    private Resolution lookUp(String name) {
        URI uri;
        try {
            uri = URI.create(base + "/" + name.replace("/", "%2F") + "/latest");
        } catch (IllegalArgumentException e) {   // spaces and other characters npm never allows in a name
            return Resolution.none("not a valid npm package name");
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
            return Resolution.none("npm registry error: " + why);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Resolution.none("npm registry error: interrupted");
        }
        if (response.statusCode() == 404) return Resolution.none("not found on npm");
        if (response.statusCode() != 200) return Resolution.none("npm registry error: " + response.statusCode());
        Object body;
        try {
            body = Json.parse(response.body());
        } catch (RuntimeException e) {
            return Resolution.none("npm registry error: unreadable answer");
        }
        String deprecated = Json.at(body, "deprecated") instanceof String s && !s.isBlank() ? "deprecated: " + s.strip() : null;
        return fromRepository(body).with(Json.str(body, "version"), deprecated);
    }

    private static Resolution fromRepository(Object body) {
        Object repository = Json.at(body, "repository");
        String url = repository instanceof Map<?, ?> ? Json.str(repository, "url") : repository == null ? "" : repository.toString();
        if (url.isBlank()) return Resolution.none("no repository listed");
        String repo = repoFromUrl(url);
        return repo != null ? Resolution.repo(repo) : Resolution.none(notOnGitHub(url));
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

    /**
     * The reason for a repository link that gives no repo: its host, or for a github.com link that names no repo
     * (an organization page, say) the link itself.
     */
    static String notOnGitHub(String url) {
        String host = hostOf(url);
        if (host.equalsIgnoreCase("github.com")) {   // hostOf drops "www."
            String u = url.strip().replaceAll("\\p{Cntrl}", "");   // registry text: no terminal control codes
            return "GitHub link isn't a repo: " + (u.length() > 100 ? u.substring(0, 100) + "…" : u);
        }
        return "repository not on GitHub: " + host;
    }

    /** The host of a repository URL, for "repository not on GitHub: <host>"; "unknown" if there is none. */
    static String hostOf(String repository) {
        String[] parts = split(repository);
        return parts == null ? "unknown" : parts[0];
    }
}
