package repomonitor;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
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
        String plain = ecosystem.equals("go") || ecosystem.equals("packagist") ? v.replaceFirst("^v(?=\\d)", "") : v;
        return VERSION.matcher(plain).matches() ? v : null;
    }
}
