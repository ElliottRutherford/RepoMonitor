package repomonitor;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Finding a Maven dependency's GitHub repo through a fake Maven Central. */
class MavenCentralTest {

    private HttpServer server;
    private final Map<String, String> files = new HashMap<>();
    private final List<String> requested = new CopyOnWriteArrayList<>();

    @AfterEach
    void stop() {
        if (server != null) server.stop(0);
    }

    private MavenCentral central() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            requested.add(path);
            String body = files.get(path);
            int status = body == null ? 404 : body.equals("500") ? 500 : 200;
            byte[] bytes = (body == null ? "" : body).getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
            if (bytes.length > 0) exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        return new MavenCentral("http://127.0.0.1:" + server.getAddress().getPort());
    }

    private void release(String group, String artifact, String version) {
        files.put("/" + group.replace('.', '/') + "/" + artifact + "/maven-metadata.xml",
                "<metadata><versioning><latest>" + version + "</latest><release>" + version
                        + "</release></versioning></metadata>");
    }

    private void pom(String group, String artifact, String version, String inner) {
        files.put("/" + group.replace('.', '/') + "/" + artifact + "/" + version + "/" + artifact + "-" + version + ".pom",
                "<project xmlns=\"http://maven.apache.org/POM/4.0.0\">" + inner + "</project>");
    }

    private static Dependencies.Resolution resolve(MavenCentral c, String name) {
        return c.resolve(new Dependencies.Dependency(name, "", false));
    }

    @Test
    void scmUrlFirst() throws Exception {
        MavenCentral c = central();
        release("com.anthropic", "anthropic-java", "3.17.0");
        pom("com.anthropic", "anthropic-java", "3.17.0",
                "<url>https://example.com/docs</url><scm><url>https://github.com/anthropics/anthropic-sdk-java</url>"
                        + "<connection>scm:git:git://github.com/wrong/one.git</connection></scm>");
        assertEquals("anthropics/anthropic-sdk-java", (resolve(c, "com.anthropic:anthropic-java")).repo());
    }

    @Test
    void fallbackOrder() throws Exception {
        MavenCentral c = central();
        release("o", "c", "1");
        pom("o", "c", "1", "<scm><connection>scm:git:git://github.com/o/c.git</connection></scm>");
        release("o", "d", "1");
        pom("o", "d", "1", "<scm><developerConnection>scm:git:ssh://git@github.com/o/d.git</developerConnection></scm>");
        release("o", "u", "1");
        pom("o", "u", "1", "<url>https://github.com/o/u</url>");
        assertEquals("o/c", resolve(c, "o:c").repo());
        assertEquals("o/d", resolve(c, "o:d").repo());
        assertEquals("o/u", resolve(c, "o:u").repo());
    }

    @Test
    void followsParents() throws Exception {
        MavenCentral c = central();
        release("com.google.guava", "guava", "33.0.0-jre");
        pom("com.google.guava", "guava", "33.0.0-jre", "<parent><groupId>com.google.guava</groupId>"
                + "<artifactId>guava-parent</artifactId><version>33.0.0-jre</version></parent>");
        pom("com.google.guava", "guava-parent", "33.0.0-jre", "<scm><url>https://github.com/google/guava</url></scm>");
        assertEquals("google/guava", resolve(c, "com.google.guava:guava").repo());
    }

    @Test
    void ownNonGitHubScmIsNotReplacedByTheParents() throws Exception {
        // commons-lang3: scm on gitbox, a distant parent (org.apache:apache) on GitHub. Maven only inherits scm
        // when the child has none, so the parent's repo is not the child's.
        MavenCentral c = central();
        release("o", "lab", "1");
        pom("o", "lab", "1", "<scm><url>https://gitlab.com/o/lab</url></scm>"
                + "<parent><groupId>o</groupId><artifactId>p</artifactId><version>2</version></parent>");
        pom("o", "p", "2", "<scm><url>https://github.com/o/p</url></scm>");
        assertEquals("repository not on GitHub: gitlab.com", (resolve(c, "o:lab")).reason());
    }

    @Test
    void homepageOnlyStillFollowsTheParent() throws Exception {
        MavenCentral c = central();
        release("o", "r", "1");
        pom("o", "r", "1", "<url>https://example.com/r</url>"
                + "<parent><groupId>o</groupId><artifactId>p</artifactId><version>2</version></parent>");
        pom("o", "p", "2", "<scm><url>https://github.com/o/p</url></scm>");
        assertEquals("o/p", resolve(c, "o:r").repo());

        release("o", "lab", "1");
        pom("o", "lab", "1", "<url>https://gitlab.com/o/lab</url>"
                + "<parent><groupId>o</groupId><artifactId>labparent</artifactId><version>1</version></parent>");
        pom("o", "labparent", "1", "<url>https://bitbucket.org/o/x</url>");
        assertEquals("repository not on GitHub: gitlab.com", resolve(c, "o:lab").reason());
    }

    @Test
    void followsRelocation() throws Exception {
        MavenCentral c = central();
        release("mysql", "mysql-connector-java", "8.0.33");
        pom("mysql", "mysql-connector-java", "8.0.33", "<distributionManagement><relocation>"
                + "<groupId>com.mysql</groupId><artifactId>mysql-connector-j</artifactId></relocation></distributionManagement>");
        release("com.mysql", "mysql-connector-j", "9.1.0");
        pom("com.mysql", "mysql-connector-j", "9.1.0", "<scm><url>https://github.com/mysql/mysql-connector-j</url></scm>");
        assertEquals("mysql/mysql-connector-j", resolve(c, "mysql:mysql-connector-java").repo());
    }

    @Test
    void relocationLoopEnds() throws Exception {
        MavenCentral c = central();
        release("o", "a", "1");
        pom("o", "a", "1", "<distributionManagement><relocation><artifactId>b</artifactId></relocation></distributionManagement>");
        release("o", "b", "1");
        pom("o", "b", "1", "<distributionManagement><relocation><artifactId>a</artifactId></relocation></distributionManagement>");
        assertEquals("no repository listed", resolve(c, "o:a").reason());
    }

    @Test
    void latestWhenNoRelease() throws Exception {
        MavenCentral c = central();
        files.put("/o/snap/maven-metadata.xml",
                "<metadata><versioning><latest>1.0-SNAPSHOT</latest></versioning></metadata>");
        pom("o", "snap", "1.0-SNAPSHOT", "<scm><url>https://github.com/o/snap</url></scm>");
        assertEquals("o/snap", resolve(c, "o:snap").repo());
    }

    @Test
    void reasons() throws Exception {
        MavenCentral c = central();
        assertEquals("not found on Maven Central", resolve(c, "o:gone").reason());
        release("o", "bare", "1");
        pom("o", "bare", "1", "<name>bare</name>");
        assertEquals("no repository listed", resolve(c, "o:bare").reason());
        files.put("/o/broken/maven-metadata.xml", "500");
        assertEquals("Maven Central error: 500", resolve(c, "o:broken").reason());
        release("o", "nopom", "1");
        assertEquals("not found on Maven Central", resolve(c, "o:nopom").reason());
        assertEquals("not found on Maven Central", resolve(c, "not-a-coordinate").reason());

        Dependencies.Resolution offline = new MavenCentral("http://127.0.0.1:1")
                .resolve(new Dependencies.Dependency("o:x", "", false));
        assertTrue(offline.reason().startsWith("Maven Central error:"), offline.reason());
    }

    @Test
    void stopsAfterFiveParents() throws Exception {
        MavenCentral c = central();
        release("o", "p0", "1");
        for (int i = 0; i < 7; i++) {
            pom("o", "p" + i, "1", "<parent><groupId>o</groupId><artifactId>p" + (i + 1)
                    + "</artifactId><version>1</version></parent>");
        }
        assertEquals("no repository listed", resolve(c, "o:p0").reason());
        assertTrue(requested.stream().filter(p -> p.endsWith(".pom")).count() <= 6, requested.toString());
    }

    @Test
    void mapRunsEveryDependency() throws Exception {
        MavenCentral c = central();
        release("o", "a", "1");
        pom("o", "a", "1", "<scm><url>https://github.com/o/a</url></scm>");
        Dependencies.Mapping m = c.map(List.of(new Dependencies.Dependency("o:a", "", true),
                new Dependencies.Dependency("o:gone", "", false)));
        assertEquals(List.of("o/a"), List.copyOf(m.repos().keySet()));
        assertEquals("o:a (dev)", m.label("o/a"));
        assertEquals("not found on Maven Central", m.unmapped().get(0).reason());
    }
    @Test
    void newestVersionAndRelocation() throws Exception {
        MavenCentral c = central();
        release("mysql", "mysql-connector-java", "8.0.33");
        pom("mysql", "mysql-connector-java", "8.0.33", "<distributionManagement><relocation>"
                + "<groupId>com.mysql</groupId><artifactId>mysql-connector-j</artifactId></relocation></distributionManagement>");
        release("com.mysql", "mysql-connector-j", "9.1.0");
        pom("com.mysql", "mysql-connector-j", "9.1.0", "<scm><url>https://github.com/mysql/mysql-connector-j</url></scm>");
        Dependencies.Resolution r = resolve(c, "mysql:mysql-connector-java");
        assertEquals("mysql/mysql-connector-j", r.repo());
        assertEquals("8.0.33", r.latest());   // the dependency's own newest version, which is what OSV is asked about
        assertEquals("moved to com.mysql:mysql-connector-j", r.deprecated());
        Dependencies.Resolution plain = resolve(c, "com.mysql:mysql-connector-j");
        assertEquals("9.1.0", plain.latest());
        assertEquals(null, plain.deprecated());
    }
}
