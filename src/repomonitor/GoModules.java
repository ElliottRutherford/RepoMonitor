package repomonitor;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Go modules: reads go.mod and finds each module's GitHub repo. */
final class GoModules {

    private static final int MAX_PAGE = 1_000_000;   // bytes read of a go-get page; the tags are in its <head>
    private static final Pattern META = Pattern.compile("<meta\\b[^>]*>", Pattern.CASE_INSENSITIVE);
    private static final Pattern ATTR = Pattern.compile("(\\w+)\\s*=\\s*(\"[^\"]*\"|'[^']*'|[^\\s\"'>]+)");

    private final String urlPrefix;
    Duration readTimeout = Duration.ofSeconds(20);   // for the whole page; tests shorten it
    private final Map<String, Dependencies.Resolution> byPrefix = new ConcurrentHashMap<>();   // tag prefix -> answer
    private final Map<String, Object> hostLocks = new ConcurrentHashMap<>();   // one lookup per host at a time
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NORMAL)   // never HTTPS -> HTTP
            .build();

    GoModules() {
        this("https://");
    }

    /** For tests: module paths are fetched as urlPrefix + path (for example http://127.0.0.1:1234/). */
    GoModules(String urlPrefix) {
        this.urlPrefix = urlPrefix;
    }

    /** The module's GitHub repo: from its path for github.com, else from its go-import / go-source tags. */
    Dependencies.Resolution resolve(Dependencies.Dependency d) {
        String path = d.name();
        if (path.startsWith("github.com/")) {
            String repo = NpmRegistry.repoFromUrl(path);
            return repo != null ? Dependencies.Resolution.repo(repo) : Dependencies.Resolution.none("not a GitHub repo path");
        }
        // Lookups on one host wait for each other, so siblings looked up together reuse the first one's answer.
        synchronized (hostLocks.computeIfAbsent(path.split("/", 2)[0], h -> new Object())) {
            return lookUp(path);
        }
    }

    private Dependencies.Resolution lookUp(String path) {
        // shortcut: a cached parent prefix answers for sub-paths (go get would fetch each page); a module with its
        // own deeper tag is only found if it is looked up first. Real vanity hosts give siblings one prefix.
        String cached = null;
        for (String prefix : byPrefix.keySet()) {
            if (covers(prefix, path) && (cached == null || prefix.length() > cached.length())) cached = prefix;
        }
        if (cached != null) return byPrefix.get(cached);
        String host = path.split("/", 2)[0];
        String page;
        int status;
        try {
            Page response = fetch(URI.create(urlPrefix + path + "?go-get=1"));
            page = response.body();
            status = response.status();
        } catch (IOException | IllegalArgumentException e) {
            String why = e.getMessage() == null || e.getMessage().isBlank() ? e.getClass().getSimpleName() : e.getMessage();
            Dependencies.Resolution r = Dependencies.Resolution.none("Go lookup error: " + why);
            byPrefix.put(host, r);   // the host is down or unreachable: its other modules fail at once, not one timeout each
            return r;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Dependencies.Resolution.none("Go lookup error: interrupted");
        }
        String[] imp = null;   // {prefix, vcs, url} with the longest prefix covering path
        List<String[]> sources = new ArrayList<>();
        Matcher tag = META.matcher(page);
        while (tag.find()) {
            Map<String, String> attrs = new LinkedHashMap<>();
            Matcher a = ATTR.matcher(tag.group());
            while (a.find()) attrs.put(a.group(1).toLowerCase(), a.group(2).replaceFirst("(?s)^([\"'])(.*)\\1$", "$2"));
            String[] f = attrs.getOrDefault("content", "").strip().split("\\s+");
            if (f.length < 2 || !covers(f[0], path)) continue;
            String name = attrs.getOrDefault("name", "");
            // the longest prefix wins; at equal length a real VCS beats "mod" (a module proxy, which names no repo)
            if (name.equals("go-import") && f.length >= 3 && (imp == null || f[0].length() > imp[0].length()
                    || f[0].length() == imp[0].length() && imp[1].equals("mod") && !f[1].equals("mod"))) imp = f;
            if (name.equals("go-source")) sources.add(f);
        }
        if (imp == null && status != 200) return Dependencies.Resolution.none("Go lookup error: HTTP " + status + " from " + host);
        if (imp == null) return Dependencies.Resolution.none("no go-import tag at " + host);   // like go get, tags count on any status
        Dependencies.Resolution r = fromTags(imp, sources);
        byPrefix.put(imp[0], r);
        return r;
    }

    private static Dependencies.Resolution fromTags(String[] imp, List<String[]> sources) {
        String repo = NpmRegistry.repoFromUrl(imp[2]);
        if (repo != null) return Dependencies.Resolution.repo(repo);
        for (String[] s : sources) {
            if (!s[0].equals(imp[0])) continue;
            for (int i = 1; i < s.length; i++) {
                if (!s[i].startsWith("https://") && !s[i].startsWith("http://")) continue;
                repo = NpmRegistry.repoFromUrl(s[i]);
                if (repo != null) return Dependencies.Resolution.repo(repo);
            }
        }
        Matcher mirror = Pattern.compile("^https://go\\.googlesource\\.com/([\\w.-]+?)(\\.git)?/?$").matcher(imp[2]);
        if (mirror.matches()) return Dependencies.Resolution.repo("golang/" + mirror.group(1));   // official GitHub mirror
        String host = imp[2].replaceFirst("^[a-z+]+://", "").split("[/:]", 2)[0];   // the page's text, not trusted as a URI
        if (host.equalsIgnoreCase("github.com")) return Dependencies.Resolution.none(NpmRegistry.notOnGitHub(imp[2]));
        return Dependencies.Resolution.none("repository not on GitHub: " + host);
    }

    /** True if prefix is the module path or one of its parent paths. */
    private static boolean covers(String prefix, String path) {
        return path.equals(prefix) || path.startsWith(prefix + "/");
    }

    private record Page(int status, String body) { }

    /** The status and the first MAX_PAGE bytes of the page, all within readTimeout (a slow host can't hang a run). */
    private Page fetch(URI uri) throws IOException, InterruptedException {
        HttpResponse<InputStream> response = http.send(HttpRequest.newBuilder(uri).timeout(readTimeout).build(),
                HttpResponse.BodyHandlers.ofInputStream());
        InputStream in = response.body();
        CompletableFuture.runAsync(() -> {
            try { in.close(); } catch (IOException ignored) { /* already closed */ }
        }, CompletableFuture.delayedExecutor(readTimeout.toMillis(), TimeUnit.MILLISECONDS));
        String body;
        try (in) {
            body = new String(in.readNBytes(MAX_PAGE), StandardCharsets.UTF_8);
        }
        return new Page(response.statusCode(), body);
    }

    static final String LOCAL = "replaced by a local folder";

    /**
     * The direct requirements of a go.mod, as text. "// indirect" ones are skipped (go.mod lists every
     * transitive module); a replace swaps in the module that actually ships.
     */
    static Dependencies.Parsed parse(String text) {
        List<String[]> requires = new ArrayList<>();          // {path, version}
        Map<String, String[]> replaces = new LinkedHashMap<>(); // old path -> {new path, new version or ""}
        String block = null;                                   // directive of the open "( … )" block
        for (String raw : text.split("\\R")) {
            int comment = raw.indexOf("//");
            boolean indirect = comment >= 0 && raw.substring(comment + 2).strip().startsWith("indirect");
            String line = (comment >= 0 ? raw.substring(0, comment) : raw).strip()
                    .replaceFirst("^(\\w+)\\(", "$1 (");   // "require(" is valid too
            if (line.isEmpty()) continue;
            if (block != null && line.equals(")")) {
                block = null;
                continue;
            }
            List<String> f = new ArrayList<>(List.of(line.replace("\"", "").split("\\s+")));
            if (block == null) {
                String directive = f.remove(0);
                if (f.size() == 1 && f.get(0).equals("(")) {
                    block = directive;
                    continue;
                }
                if (!f.isEmpty() && f.get(f.size() - 1).equals("(")) f.remove(f.size() - 1);
                handle(directive, f, indirect, requires, replaces);
            } else {
                handle(block, f, indirect, requires, replaces);
            }
        }
        List<Dependencies.Dependency> deps = new ArrayList<>();
        List<Dependencies.Unmapped> unread = new ArrayList<>();
        for (String[] r : requires) {
            String[] to = replaces.get(r[0]);
            if (to == null) {
                deps.add(new Dependencies.Dependency(r[0], r[1], false));
            } else if (to[0].startsWith(".") || to[0].startsWith("/") || to[0].matches("[A-Za-z]:[\\\\/].*")) {   // a folder path
                unread.add(new Dependencies.Unmapped(new Dependencies.Dependency(r[0], r[1], false), LOCAL));
            } else {
                deps.add(new Dependencies.Dependency(to[0], to[1].isEmpty() ? r[1] : to[1], false));
            }
        }
        return new Dependencies.Parsed("go", deps, unread);
    }

    /** One require or replace entry (fields without the directive); other directives are ignored. */
    private static void handle(String directive, List<String> f, boolean indirect, List<String[]> requires,
                               Map<String, String[]> replaces) {
        if (directive.equals("require") && f.size() >= 2 && !indirect) {
            requires.add(new String[] {f.get(0), f.get(1)});
        } else if (directive.equals("replace")) {
            int arrow = f.indexOf("=>");
            if (arrow < 1 || arrow + 1 >= f.size()) return;
            // shortcut: a versioned left side ("a v1.2.0 => …") is applied to any version, go.mod requires only one
            replaces.put(f.get(0), new String[] {f.get(arrow + 1), arrow + 2 < f.size() ? f.get(arrow + 2) : ""});
        }
    }
}
