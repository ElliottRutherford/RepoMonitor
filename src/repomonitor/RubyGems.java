package repomonitor;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

import repomonitor.Dependencies.Dependency;
import repomonitor.Dependencies.Resolution;

/** Finds the GitHub repository of a Ruby gem from its links on RubyGems. */
final class RubyGems {

    private static final Pacer PACER = new Pacer();   // shared by every lookup thread of the process

    private final String base;
    private final Duration gap;
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    RubyGems() {
        this("https://rubygems.org", Duration.ofMillis(100));   // RubyGems' limit: 10 API requests per second
    }

    /** For tests: a fake RubyGems at base, with requests started at least gap apart. */
    RubyGems(String base, Duration gap) {
        this.base = base;
        this.gap = gap;
    }

    Resolution resolve(Dependency d) {
        if (d.spec().contains("://")) {   // a github: or GitHub git: gem: no lookup needed
            String repo = PythonFiles.gitHubRepo(d.spec());
            return repo != null ? Resolution.repo(repo) : Resolution.none(NpmRegistry.NON_REGISTRY);
        }
        URI uri;
        try {
            uri = URI.create(base + "/api/v1/gems/" + d.name() + ".json");
        } catch (IllegalArgumentException e) {
            return Resolution.none("not found on RubyGems");
        }
        HttpResponse<String> response;
        try {
            PACER.await(gap);
            response = http.send(HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(20))
                    .header("Accept", "application/json").header("User-Agent", CratesIo.USER_AGENT).build(),
                    HttpResponse.BodyHandlers.ofString());
        } catch (IOException e) {
            String why = e.getMessage() == null || e.getMessage().isBlank() ? e.getClass().getSimpleName() : e.getMessage();
            return Resolution.none("RubyGems error: " + why);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Resolution.none("RubyGems error: interrupted");
        }
        if (response.statusCode() == 404) return Resolution.none("not found on RubyGems");
        if (response.statusCode() != 200) return Resolution.none("RubyGems error: " + response.statusCode());
        Object body;
        try {
            body = Json.parse(response.body());
        } catch (RuntimeException e) {
            return Resolution.none("RubyGems error: unreadable answer");
        }
        return fromLinks(body).with(Json.str(body, "version"), null);
    }

    private static Resolution fromLinks(Object body) {
        String firstLink = null;
        for (Object[] path : new Object[][] {{"source_code_uri"}, {"homepage_uri"}, {"metadata", "source_code_uri"},
                {"metadata", "homepage_uri"}, {"bug_tracker_uri"}, {"metadata", "bug_tracker_uri"}}) {
            String url = Json.str(body, path).strip();
            if (url.isEmpty()) continue;
            String repo = PythonFiles.gitHubRepo(url);
            if (repo != null) return Resolution.repo(repo);
            if (firstLink == null && path[path.length - 1].equals("source_code_uri")) firstLink = url;
        }
        return firstLink == null ? Resolution.none("no repository listed")
                : Resolution.none(NpmRegistry.notOnGitHub(firstLink));
    }
}
