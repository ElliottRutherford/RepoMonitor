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
import java.util.Map;
import java.util.regex.Pattern;

/** Known vulnerabilities from OSV.dev, for exactly pinned versions and for each package's newest release. */
final class Vulnerabilities {

    /** One package version to ask about; ecosystem is this tool's id (npm, pypi, maven, ...). */
    record Query(String ecosystem, String name, String version) {}

    private static final Map<String, String> OSV_ECOSYSTEM = Map.of("npm", "npm", "pypi", "PyPI", "maven", "Maven",
            "go", "Go", "cargo", "crates.io", "rubygems", "RubyGems", "packagist", "Packagist", "nuget", "NuGet", "pub", "Pub");
    private static final int BATCH = 1000;   // OSV.dev's limit per querybatch request

    private final String base;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

    Vulnerabilities() {
        this("https://api.osv.dev");
    }

    Vulnerabilities(String base) {
        this.base = base;
    }

    /**
     * The mapping with each package's warnings: its deprecation note, then known vulnerabilities in the version the
     * build file pins exactly, then those unfixed in the newest release (left out when that is the pinned version).
     * If OSV.dev can't be asked, the deprecation notes stay and the mapping gets a vulnerability note instead.
     */
    static Dependencies.Mapping annotate(String ecosystem, Dependencies.Mapping m,
                                         Map<Dependencies.Dependency, Dependencies.Resolution> facts, Vulnerabilities osv) {
        return annotate(ecosystem, m, facts, null, osv);
    }

    /**
     * As annotate(), and with a lock file: a direct dependency it lists is checked at its locked version (in place of
     * the pinned one), and the packages the dependencies pull in are checked too; those with findings go in transitive.
     */
    static Dependencies.Mapping annotate(String ecosystem, Dependencies.Mapping m,
                                         Map<Dependencies.Dependency, Dependencies.Resolution> facts, LockFiles.Lock lock,
                                         Vulnerabilities osv) {
        Map<String, String> lockedVersions = lock == null ? Map.of() : lock.direct();
        Map<Dependencies.Dependency, List<String>> warnings = new LinkedHashMap<>();
        List<Query> queries = new ArrayList<>();
        List<Dependencies.Dependency> asked = new ArrayList<>();
        List<String> kinds = new ArrayList<>();   // "locked", "pinned" or "newest", per query
        facts.forEach((d, r) -> {
            if (r.deprecated() != null) warnings.computeIfAbsent(d, k -> new ArrayList<>()).add(r.deprecated());
            String locked = lockedVersions.get(d.name());
            String pinned = locked != null ? locked : pinned(ecosystem, d.spec());
            if (pinned != null) {
                queries.add(new Query(ecosystem, d.name(), pinned));
                asked.add(d);
                kinds.add(locked != null ? "locked" : "pinned");
            }
            if (r.latest() != null && (pinned == null || !bare(pinned).equals(bare(r.latest())))) {
                queries.add(new Query(ecosystem, d.name(), r.latest()));
                asked.add(d);
                kinds.add("newest");
            }
        });
        int direct = queries.size();
        List<LockFiles.Locked> pulledIn = lock == null ? List.of() : lock.transitive();
        for (LockFiles.Locked p : pulledIn) queries.add(new Query(ecosystem, p.name(), p.version()));
        List<Dependencies.Vulnerable> transitive = new ArrayList<>();
        String note = null;
        try {
            // direct dependencies first and on their own: a failure with the (much longer) pulled-in list mustn't lose them
            List<List<String>> ids = osv.ids(queries.subList(0, direct));
            for (int i = 0; i < direct; i++) {
                List<String> found = ids.get(i);
                if (found.isEmpty()) continue;
                String version = queries.get(i).version();
                String text = !kinds.get(i).equals("newest")
                        ? found.size() + (found.size() == 1 ? " known vulnerability" : " known vulnerabilities") + " in " + kinds.get(i) + " " + version
                        : found.size() + (found.size() == 1 ? " vulnerability" : " vulnerabilities") + " unfixed in the newest release " + version;
                warnings.computeIfAbsent(asked.get(i), k -> new ArrayList<>()).add(text + ": " + String.join(", ", found));
            }
        } catch (IOException e) {
            note = "vulnerability check failed: " + why(e);
        }
        if (note == null && !pulledIn.isEmpty()) {
            try {
                List<List<String>> ids = osv.ids(queries.subList(direct, queries.size()));
                for (int i = 0; i < ids.size(); i++) {
                    if (!ids.get(i).isEmpty()) transitive.add(new Dependencies.Vulnerable(pulledIn.get(i), ids.get(i)));
                }
                transitive.sort(java.util.Comparator.comparingInt((Dependencies.Vulnerable t) -> -t.ids().size())
                        .thenComparing(t -> t.pkg().name()));
            } catch (IOException e) {
                note = "vulnerability check failed for the packages your dependencies pull in: " + why(e);
            }
        }
        return new Dependencies.Mapping(m.repos(), m.unmapped(), warnings, note, lock, transitive);
    }

    private static String why(IOException e) {
        return e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
    }

    private static String bare(String version) {
        return version.replaceFirst("^v(?=\\d)", "");
    }

    /** The vulnerability IDs of each query, in query order (an empty list for none). */
    List<List<String>> ids(List<Query> queries) throws IOException {
        List<List<String>> all = new ArrayList<>();
        for (int from = 0; from < queries.size(); from += BATCH) {
            all.addAll(batch(queries.subList(from, Math.min(queries.size(), from + BATCH))));
        }
        return all;
    }

    private List<List<String>> batch(List<Query> queries) throws IOException {
        StringBuilder body = new StringBuilder("{\"queries\": [");
        for (int i = 0; i < queries.size(); i++) {
            Query q = queries.get(i);
            if (i > 0) body.append(", ");
            body.append("{\"package\": {\"name\": ").append(Json.quote(q.name()))
                .append(", \"ecosystem\": ").append(Json.quote(OSV_ECOSYSTEM.getOrDefault(q.ecosystem(), q.ecosystem())))
                .append("}, \"version\": ").append(Json.quote(q.version())).append("}");
        }
        body.append("]}");
        HttpResponse<String> response;
        try {
            response = http.send(HttpRequest.newBuilder(URI.create(base + "/v1/querybatch")).timeout(Duration.ofSeconds(20))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body.toString())).build(), HttpResponse.BodyHandlers.ofString());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted");
        }
        if (response.statusCode() != 200) throw new IOException("OSV.dev answered " + response.statusCode());
        List<List<String>> out = new ArrayList<>();
        try {
            if (Json.at(Json.parse(response.body()), "results") instanceof List<?> results && results.size() == queries.size()) {
                for (Object result : results) {
                    List<String> ids = new ArrayList<>();
                    if (Json.at(result, "vulns") instanceof List<?> vulns) {
                        for (Object v : vulns) if (Json.at(v, "id") instanceof String id) ids.add(id);
                    }
                    out.add(ids);
                }
                return out;
            }
        } catch (RuntimeException e) {
            // falls through to the error below
        }
        throw new IOException("unreadable answer from OSV.dev");
    }

    /** A plain version: 1.2.3, with an optional -pre and +build part. */
    private static final Pattern VERSION = Pattern.compile("\\d+(\\.\\d+)*(-[0-9A-Za-z.-]+)?(\\+[0-9A-Za-z.-]+)?");

    /** The version a build file pins exactly, or null for a range, a variable or nothing. */
    static String pinned(String ecosystem, String spec) {
        String s = spec == null ? "" : spec.strip();
        if (s.isEmpty()) return null;
        String v = switch (ecosystem) {
            case "go" -> s;   // go.mod versions are always exact
            case "maven", "nuget" -> s.matches(".*[\\[\\](),$+*].*") ? null : s;
            case "pypi" -> s.startsWith("==") && !s.startsWith("===") ? s.substring(2).strip() : null;
            case "cargo" -> s.startsWith("=") ? s.substring(1).strip() : null;
            case "rubygems" -> s.startsWith("=") ? s.substring(1).strip() : s;
            default -> s;   // npm, Composer, pub: a bare version (Composer may write v1.2.3)
        };
        if (v == null) return null;
        // npm and Cargo read 4.17 as a range (4.17.x); only a full major.minor.patch is exact there
        if ((ecosystem.equals("npm") || ecosystem.equals("cargo")) && !v.matches("\\d+\\.\\d+\\.\\d+([-+].*)?")) return null;
        String plain = ecosystem.equals("go") || ecosystem.equals("packagist") ? v.replaceFirst("^v(?=\\d)", "") : v;
        return VERSION.matcher(plain).matches() ? v : null;
    }
}
