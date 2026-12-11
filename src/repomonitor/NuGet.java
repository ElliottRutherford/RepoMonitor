package repomonitor;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

import org.w3c.dom.Element;

import repomonitor.Dependencies.Dependency;
import repomonitor.Dependencies.Resolution;

/**
 * Finds the GitHub repository of a NuGet package from the newest version's .nuspec in nuget.org's flat container
 * (static files; NuGet publishes no rate limit for them, so no pacing).
 */
final class NuGet {

    private static final Pattern ID = Pattern.compile("[A-Za-z0-9_.-]+");

    private final String base;
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    NuGet() {
        this("https://api.nuget.org/v3-flatcontainer");
    }

    /** For tests: a fake flat container at base. */
    NuGet(String base) {
        this.base = base;
    }

    Resolution resolve(Dependency d) {
        if (!ID.matcher(d.name()).matches()) return Resolution.none("not found on NuGet");
        String id = d.name().toLowerCase(Locale.ROOT);
        try {
            HttpResponse<String> index = get(id + "/index.json");
            if (index.statusCode() == 404) return Resolution.none("not found on NuGet");
            if (index.statusCode() != 200) return Resolution.none("NuGet error: " + index.statusCode());
            Object versions = Json.at(Json.parse(index.body()), "versions");
            if (!(versions instanceof List<?> list) || list.isEmpty()) return Resolution.none("not found on NuGet");
            String version = String.valueOf(list.get(list.size() - 1));   // listed oldest first
            for (int i = list.size() - 1; i >= 0; i--) {
                if (!String.valueOf(list.get(i)).contains("-")) { version = String.valueOf(list.get(i)); break; }
            }
            version = version.toLowerCase(Locale.ROOT);
            HttpResponse<String> nuspec = get(id + "/" + version + "/" + id + ".nuspec");
            if (nuspec.statusCode() != 200) return Resolution.none("NuGet error: " + nuspec.statusCode() + " for the .nuspec");
            Element metadata = JavaBuildFiles.children(
                    JavaBuildFiles.xml(nuspec.body().replaceFirst("^\\uFEFF", ""), ".nuspec").getDocumentElement(), "metadata")
                    .stream().findFirst().orElse(null);
            List<Element> repository = JavaBuildFiles.children(metadata, "repository");
            String repoUrl = repository.isEmpty() ? "" : repository.get(0).getAttribute("url").strip();
            String projectUrl = JavaBuildFiles.text(metadata, "projectUrl");
            String chosen = JavaBuildFiles.text(metadata, "version");   // the nuspec keeps the version's own capitals
            chosen = chosen.isEmpty() ? version : chosen;
            for (String url : List.of(repoUrl, projectUrl)) {
                String repo = url.isEmpty() ? null : PythonFiles.gitHubRepo(url);
                if (repo != null) return Resolution.repo(repo).with(chosen, null);
            }
            String first = !repoUrl.isEmpty() ? repoUrl : projectUrl;
            return (first.isEmpty() ? Resolution.none("no repository listed")
                    : Resolution.none(NpmRegistry.notOnGitHub(first))).with(chosen, null);
        } catch (IOException e) {
            String why = e.getMessage() == null || e.getMessage().isBlank() ? e.getClass().getSimpleName() : e.getMessage();
            return Resolution.none("NuGet error: " + why);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Resolution.none("NuGet error: interrupted");
        } catch (RuntimeException e) {   // unreadable JSON or XML
            return Resolution.none("NuGet error: unreadable answer");
        }
    }

    private HttpResponse<String> get(String path) throws IOException, InterruptedException {
        return http.send(HttpRequest.newBuilder(URI.create(base + "/" + path)).timeout(Duration.ofSeconds(20))
                .header("User-Agent", CratesIo.USER_AGENT).build(), HttpResponse.BodyHandlers.ofString());
    }
}
