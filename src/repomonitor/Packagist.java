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

/**
 * Finds the GitHub repository of a Composer package from Packagist's static metadata files, which Packagist asks
 * clients to prefer over its API. No pacing: Packagist allows 10 concurrent requests, and lookups run 8 at a time.
 */
final class Packagist {

    private static final Pattern NAME = Pattern.compile("[a-z0-9][a-z0-9_.-]*/[a-z0-9][a-z0-9_.-]*");

    private final String base;
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    Packagist() {
        this("https://repo.packagist.org");
    }

    /** For tests: a fake Packagist at base. */
    Packagist(String base) {
        this.base = base;
    }

    Resolution resolve(Dependency d) {
        String name = d.name().toLowerCase(Locale.ROOT);
        if (!NAME.matcher(name).matches()) return Resolution.none("not found on Packagist");
        Object newest = null;
        for (String file : new String[] {name, name + "~dev"}) {   // packages with no tagged release live in ~dev
            HttpResponse<String> response;
            try {
                response = http.send(HttpRequest.newBuilder(URI.create(base + "/p2/" + file + ".json"))
                        .timeout(Duration.ofSeconds(20))
                        .header("Accept", "application/json").header("User-Agent", CratesIo.USER_AGENT).build(),
                        HttpResponse.BodyHandlers.ofString());
            } catch (IOException e) {
                String why = e.getMessage() == null || e.getMessage().isBlank() ? e.getClass().getSimpleName() : e.getMessage();
                return Resolution.none("Packagist error: " + why);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return Resolution.none("Packagist error: interrupted");
            }
            if (response.statusCode() == 404) return Resolution.none("not found on Packagist");
            if (response.statusCode() != 200) return Resolution.none("Packagist error: " + response.statusCode());
            try {
                newest = Json.at(Json.parse(response.body()), "packages", name, 0);   // versions are listed newest first
            } catch (RuntimeException e) {
                return Resolution.none("Packagist error: unreadable answer");
            }
            if (newest != null) break;
        }
        String source = Json.str(newest, "source", "url").strip();
        for (String url : new String[] {source, Json.str(newest, "support", "source"), Json.str(newest, "homepage")}) {
            String u = url.strip().replaceFirst("^git@github\\.com:", "https://github.com/");
            if (u.isEmpty()) continue;
            String repo = PythonFiles.gitHubRepo(u);
            if (repo != null) return Resolution.repo(repo);
        }
        return source.isEmpty() ? Resolution.none("no repository listed")
                : Resolution.none("repository not on GitHub: " + NpmRegistry.hostOf(source));
    }
}
