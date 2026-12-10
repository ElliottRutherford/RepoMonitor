package repomonitor;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

import repomonitor.Dependencies.Dependency;
import repomonitor.Dependencies.Resolution;

/** Finds the GitHub repository of a Rust crate from its crates.io links. */
final class CratesIo {

    /** crates.io asks API clients to name themselves and how to reach their maker. */
    static final String USER_AGENT = "repo-health-monitor (https://github.com/ElliottRutherford/RepoMonitor)";

    private static final Object SLOT_LOCK = new Object();
    private static long nextStart = System.nanoTime();   // shared by every lookup thread of the process

    private final String base;
    private final Duration gap;
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    CratesIo() {
        this("https://crates.io", Duration.ofSeconds(1));   // crates.io's limit: 1 request per second
    }

    /** For tests: a fake crates.io at base, with requests started at least gap apart. */
    CratesIo(String base, Duration gap) {
        this.base = base;
        this.gap = gap;
    }

    Resolution resolve(Dependency d) {
        if (d.spec().contains("://")) {   // a git dependency on GitHub: no lookup needed
            String repo = PythonFiles.gitHubRepo(d.spec());
            return repo != null ? Resolution.repo(repo) : Resolution.none(NpmRegistry.NON_REGISTRY);
        }
        URI uri;
        try {
            uri = URI.create(base + "/api/v1/crates/" + d.name());
        } catch (IllegalArgumentException e) {
            return Resolution.none("not found on crates.io");
        }
        HttpResponse<String> response;
        try {
            waitForSlot();
            response = http.send(HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(20))
                    .header("Accept", "application/json").header("User-Agent", USER_AGENT).build(),
                    HttpResponse.BodyHandlers.ofString());
        } catch (IOException e) {
            String why = e.getMessage() == null || e.getMessage().isBlank() ? e.getClass().getSimpleName() : e.getMessage();
            return Resolution.none("crates.io error: " + why);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Resolution.none("crates.io error: interrupted");
        }
        if (response.statusCode() == 404) return Resolution.none("not found on crates.io");
        if (response.statusCode() != 200) return Resolution.none("crates.io error: " + response.statusCode());
        Object body;
        try {
            body = Json.parse(response.body());
        } catch (RuntimeException e) {
            return Resolution.none("crates.io error: unreadable answer");
        }
        String repository = Json.str(body, "crate", "repository").strip();
        String homepage = Json.str(body, "crate", "homepage").strip();
        for (String url : new String[] {repository, homepage}) {
            String repo = PythonFiles.gitHubRepo(url);
            if (repo != null) return Resolution.repo(repo);
        }
        if (repository.isEmpty()) return Resolution.none("no repository listed");
        return Resolution.none("repository not on GitHub: " + NpmRegistry.hostOf(repository));
    }

    /** Blocks until this request's turn: starts are at least gap apart across all threads. */
    private void waitForSlot() throws InterruptedException {
        long start;
        synchronized (SLOT_LOCK) {
            start = Math.max(System.nanoTime(), nextStart);
            nextStart = start + gap.toNanos();
        }
        long wait = start - System.nanoTime();
        if (wait > 0) Thread.sleep(Duration.ofNanos(wait));
    }
}
