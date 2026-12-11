package repomonitor;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Locale;
import java.util.regex.Pattern;

import repomonitor.Dependencies.Dependency;
import repomonitor.Dependencies.Resolution;

/** Finds the GitHub repository of a Dart package from pub.dev's package API (the newest version's pubspec links). */
final class PubDev {

    private static final Pattern NAME = Pattern.compile("[a-z0-9_]+");

    private final String base;
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    PubDev() {
        this("https://pub.dev");
    }

    /** For tests: a fake pub.dev at base. */
    PubDev(String base) {
        this.base = base;
    }

    Resolution resolve(Dependency d) {
        String fromSpec = PythonFiles.gitHubRepo(d.spec());   // a git: dependency on GitHub needs no lookup
        if (fromSpec != null) return Resolution.repo(fromSpec);
        String name = d.name().toLowerCase(Locale.ROOT);
        if (!NAME.matcher(name).matches()) return Resolution.none("not found on pub.dev");
        HttpResponse<String> response;
        try {
            response = http.send(HttpRequest.newBuilder(URI.create(base + "/api/packages/" + name))
                    .timeout(Duration.ofSeconds(20))
                    .header("Accept", "application/json").header("User-Agent", CratesIo.USER_AGENT).build(),
                    HttpResponse.BodyHandlers.ofString());
        } catch (IOException e) {
            String why = e.getMessage() == null || e.getMessage().isBlank() ? e.getClass().getSimpleName() : e.getMessage();
            return Resolution.none("pub.dev error: " + why);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Resolution.none("pub.dev error: interrupted");
        }
        if (response.statusCode() == 404) return Resolution.none("not found on pub.dev");
        if (response.statusCode() != 200) return Resolution.none("pub.dev error: " + response.statusCode());
        Object root;
        try {
            root = Json.parse(response.body());
        } catch (RuntimeException e) {
            return Resolution.none("pub.dev error: unreadable answer");
        }
        String note = null;
        if (Boolean.TRUE.equals(Json.at(root, "isDiscontinued"))) {
            String by = Json.at(root, "replacedBy") instanceof String s ? s.strip() : "";
            note = by.isEmpty() ? "discontinued" : "discontinued; use " + by + " instead";
        }
        return fromLinks(Json.at(root, "latest", "pubspec"))
                .with(Json.at(root, "latest", "version") instanceof String v ? v : null, note);
    }

    private static Resolution fromLinks(Object pubspec) {
        String first = null;   // the first link given, for the reason
        for (String key : new String[] {"repository", "homepage", "issue_tracker"}) {
            if (!(Json.at(pubspec, key) instanceof String url) || url.isBlank()) continue;   // links are strings
            String repo = PythonFiles.gitHubRepo(url.strip());
            if (repo != null) return Resolution.repo(repo);
            if (first == null) first = url.strip();
        }
        return first == null ? Resolution.none("no repository listed") : Resolution.none(NpmRegistry.notOnGitHub(first));
    }
}
