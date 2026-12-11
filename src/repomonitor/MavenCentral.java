package repomonitor;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;

import org.w3c.dom.Element;

import repomonitor.Dependencies.Dependency;
import repomonitor.Dependencies.Mapping;
import repomonitor.Dependencies.Resolution;

/**
 * Finds the GitHub repository of a Maven dependency ("group:artifact"): the newest release's POM on Maven
 * Central, its scm and url, then its parent POMs.
 */
final class MavenCentral {

    private static final int MAX_PARENTS = 5;

    private final String base;
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    MavenCentral() {
        this("https://repo1.maven.org/maven2");
    }

    /** For tests: a fake repository at base (for example http://127.0.0.1:1234). */
    MavenCentral(String base) {
        this.base = base;
    }

    Mapping map(List<Dependency> deps) throws InterruptedException {
        return Dependencies.map(deps, List.of(), this::resolve);
    }

    /** Thrown inside resolve to end it with a reason. */
    private static final class Stop extends Exception {
        private Stop(String reason) { super(reason, null, false, false); }
    }

    Resolution resolve(Dependency d) {
        String[] ga = d.name().split(":");
        if (ga.length != 2 || ga[0].isBlank() || ga[1].isBlank()) return Resolution.none("not found on Maven Central");
        return resolve(ga[0], ga[1], 0);
    }

    private static final int MAX_RELOCATIONS = 3;

    private Resolution resolve(String startGroup, String startArtifact, int relocations) {
        try {
            Element metadata = fetch(folder(startGroup, startArtifact) + "maven-metadata.xml", "not found on Maven Central");
            Element versioning = JavaBuildFiles.children(metadata, "versioning").stream().findFirst().orElse(null);
            String version = JavaBuildFiles.text(versioning, "release");
            if (version.isEmpty()) version = JavaBuildFiles.text(versioning, "latest");
            if (version.isEmpty()) return Resolution.none("not found on Maven Central");
            Resolution r = fromPoms(startGroup, startArtifact, version, relocations);
            return r.with(version, r.deprecated());   // the dependency's own newest version, also after a relocation
        } catch (Stop s) {
            return Resolution.none(s.getMessage());
        }
    }

    private Resolution fromPoms(String startGroup, String startArtifact, String version, int relocations) throws Stop {
        {
            String group = startGroup;
            String artifact = startArtifact;
            String firstUrl = null;
            for (int level = 0; level <= MAX_PARENTS; level++) {
                Element pom = fetch(folder(group, artifact) + version + "/" + artifact + "-" + version + ".pom",
                        level == 0 ? "not found on Maven Central" : null);
                if (pom == null) break;   // a parent that isn't there: stop looking
                if (level == 0 && relocations < MAX_RELOCATIONS) {   // moved, e.g. mysql:mysql-connector-java
                    Element moved = JavaBuildFiles.children(JavaBuildFiles.children(pom, "distributionManagement")
                            .stream().findFirst().orElse(null), "relocation").stream().findFirst().orElse(null);
                    if (moved != null) {
                        String g = JavaBuildFiles.text(moved, "groupId");
                        String a = JavaBuildFiles.text(moved, "artifactId");
                        g = g.isEmpty() ? group : g;
                        a = a.isEmpty() ? artifact : a;
                        if (!(g.equals(group) && a.equals(artifact))) {
                            Resolution there = resolve(g, a, relocations + 1);   // keeps the last move of a chain
                            return there.with(null, there.deprecated() != null ? there.deprecated() : "moved to " + g + ":" + a);
                        }
                    }
                }
                Element scm = JavaBuildFiles.children(pom, "scm").stream().findFirst().orElse(null);
                for (String url : List.of(JavaBuildFiles.text(scm, "url"), JavaBuildFiles.text(scm, "connection"),
                        JavaBuildFiles.text(scm, "developerConnection"), JavaBuildFiles.text(pom, "url"))) {
                    String u = url.replaceFirst("^scm:(git:)?", "").strip();
                    if (u.isEmpty()) continue;
                    String repo = NpmRegistry.repoFromUrl(u);
                    if (repo != null) return Resolution.repo(repo);
                    if (firstUrl == null) firstUrl = u;
                }
                // Maven inherits scm only when a POM has none, so its own non-GitHub scm ends the search.
                boolean ownScm = !(JavaBuildFiles.text(scm, "url") + JavaBuildFiles.text(scm, "connection")
                        + JavaBuildFiles.text(scm, "developerConnection")).isBlank();
                Element parent = JavaBuildFiles.children(pom, "parent").stream().findFirst().orElse(null);
                if (parent == null || ownScm) break;
                group = JavaBuildFiles.text(parent, "groupId");
                artifact = JavaBuildFiles.text(parent, "artifactId");
                version = JavaBuildFiles.text(parent, "version");
                if (group.isEmpty() || artifact.isEmpty() || version.isEmpty() || version.contains("${")) break;
            }
            return Resolution.none(firstUrl == null ? "no repository listed" : NpmRegistry.notOnGitHub(firstUrl));
        }
    }

    private String folder(String group, String artifact) {
        return base + "/" + group.replace('.', '/') + "/" + artifact + "/";
    }

    /**
     * The root element of the XML at url. A 404 ends the lookup with notFound, or returns null when notFound is
     * null; other failures end it with "Maven Central error: ...".
     */
    private Element fetch(String url, String notFound) throws Stop {
        HttpResponse<String> response;
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(20)).build();
            response = http.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (IllegalArgumentException e) {
            throw new Stop("not found on Maven Central");   // a name no URL can hold
        } catch (IOException e) {
            String why = e.getMessage() == null || e.getMessage().isBlank() ? e.getClass().getSimpleName() : e.getMessage();
            throw new Stop("Maven Central error: " + why);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new Stop("Maven Central error: interrupted");
        }
        if (response.statusCode() == 404) {
            if (notFound == null) return null;
            throw new Stop(notFound);
        }
        if (response.statusCode() != 200) throw new Stop("Maven Central error: " + response.statusCode());
        try {
            return JavaBuildFiles.xml(response.body(), "file from Maven Central").getDocumentElement();
        } catch (IllegalArgumentException e) {
            throw new Stop("Maven Central error: unreadable answer");
        }
    }
}
