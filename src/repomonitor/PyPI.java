package repomonitor;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import repomonitor.Dependencies.Dependency;
import repomonitor.Dependencies.Resolution;

/** Finds the GitHub repository of a Python package from its links on PyPI. */
final class PyPI {

    /** github.com paths whose first part is a GitHub page, not a user or organization. */
    private static final Set<String> NOT_OWNERS = Set.of("sponsors", "orgs", "marketplace", "apps", "features",
            "topics", "settings", "login", "about", "collections");

    private final String base;
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    PyPI() {
        this("https://pypi.org");
    }

    /** For tests: a fake PyPI at base (for example http://127.0.0.1:1234). */
    PyPI(String base) {
        this.base = base;
    }

    Resolution resolve(Dependency d) {
        if (d.spec().contains("://")) {   // a URL dependency: no lookup needed
            String repo = PythonFiles.gitHubRepo(d.spec());
            return repo != null ? Resolution.repo(repo) : Resolution.none(NpmRegistry.NON_REGISTRY);
        }
        URI uri;
        try {
            uri = URI.create(base + "/pypi/" + PythonFiles.normalize(d.name()) + "/json");
        } catch (IllegalArgumentException e) {
            return Resolution.none("not found on PyPI");
        }
        HttpResponse<String> response;
        try {
            response = http.send(HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(20))
                    .header("Accept", "application/json").build(), HttpResponse.BodyHandlers.ofString());
        } catch (IOException e) {
            String why = e.getMessage() == null || e.getMessage().isBlank() ? e.getClass().getSimpleName() : e.getMessage();
            return Resolution.none("PyPI error: " + why);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Resolution.none("PyPI error: interrupted");
        }
        if (response.statusCode() == 404) return Resolution.none("not found on PyPI");
        if (response.statusCode() != 200) return Resolution.none("PyPI error: " + response.statusCode());
        Object body;
        try {
            body = Json.parse(response.body());
        } catch (RuntimeException e) {
            return Resolution.none("PyPI error: unreadable answer");
        }
        return fromLinks(Json.at(body, "info", "project_urls"), Json.str(body, "info", "home_page"))
                .with(Json.str(body, "info", "version"), null);
    }

    /** Labelled source links first, then any GitHub link, then the homepage. */
    private static Resolution fromLinks(Object projectUrls, String homePage) {
        List<String> labelled = new ArrayList<>();
        List<String> others = new ArrayList<>();
        if (projectUrls instanceof Map<?, ?> links) {
            for (Map.Entry<?, ?> e : links.entrySet()) {
                if (e.getValue() == null || e.getValue().toString().isBlank()) continue;
                String label = e.getKey().toString().toLowerCase(Locale.ROOT);
                boolean source = label.contains("source") || label.contains("repository")   // not "Code of Conduct"
                        || label.equals("code") || label.equals("github");
                (source ? labelled : others).add(e.getValue().toString().strip());
            }
        }
        List<String> order = new ArrayList<>(labelled);
        order.addAll(others);
        if (!homePage.isBlank()) order.add(homePage.strip());
        String firstReason = null;
        for (String url : order) {
            String host = NpmRegistry.hostOf(url);
            // other links (docs, changelog) say nothing about where the code lives
            boolean source = labelled.contains(url) || url.equals(homePage.strip());
            if (host.equalsIgnoreCase("github.com") || host.equalsIgnoreCase("www.github.com")) {
                String repo = NpmRegistry.repoFromUrl(url);
                if (repo != null && !NOT_OWNERS.contains(repo.substring(0, repo.indexOf('/')).toLowerCase(Locale.ROOT))) {
                    return Resolution.repo(repo);
                }
                if (repo == null && firstReason == null && source) firstReason = NpmRegistry.notOnGitHub(url);   // an org page
            } else if (firstReason == null && source) {
                firstReason = NpmRegistry.notOnGitHub(url);
            }
        }
        return Resolution.none(firstReason == null ? "no repository listed" : firstReason);
    }
}
