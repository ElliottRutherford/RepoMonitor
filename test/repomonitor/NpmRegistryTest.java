package repomonitor;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Reading package.json and turning npm's repository URLs into owner/name. */
class NpmRegistryTest {

    static Dependencies.Dependency dep(String name, String spec, boolean dev) {
        return new Dependencies.Dependency(name, spec, dev);
    }

    @Test
    void parsesBothSectionsInOrder() {
        String json = """
                {"name": "app",
                 "dependencies": {"a": "^1.0.0", "b": "~2"},
                 "devDependencies": {"c": "3", "a": "^1.0.0"}}""";
        assertEquals(List.of(dep("a", "^1.0.0", false), dep("b", "~2", false), dep("c", "3", true)),
                NpmRegistry.parse(json));
    }

    @Test
    void emptyAndMissingSectionsGiveNoDependencies() {
        assertTrue(NpmRegistry.parse("{}").isEmpty());
        assertTrue(NpmRegistry.parse("{\"name\": \"x\", \"dependencies\": {}}").isEmpty());
    }

    @Test
    void stripsByteOrderMark() {
        assertEquals(List.of(dep("a", "1", false)), NpmRegistry.parse("﻿{\"dependencies\":{\"a\":\"1\"}}"));
    }

    @Test
    void rejectsInvalidJson() {
        for (String bad : List.of("{ nope", "[1]", "")) {
            IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> NpmRegistry.parse(bad));
            assertTrue(e.getMessage().startsWith("Not a valid package.json"), e.getMessage());
        }
    }

    @Test
    void repoFromUrlForms() {
        for (String url : List.of("git+https://github.com/o/r.git", "git://github.com/o/r.git",
                "git@github.com:o/r.git", "https://github.com/o/r/tree/main/packages/x",
                "https://github.com/o/r#readme", "https://github.com/o/r/", "github:o/r", "o/r",
                "git+ssh://git@github.com/o/r.git", "https://www.github.com/o/r")) {
            assertEquals("o/r", NpmRegistry.repoFromUrl(url), url);
        }
        assertEquals("Owner/Repo", NpmRegistry.repoFromUrl("https://github.com/Owner/Repo.git"));
        for (String url : List.of("git+ssh://git@github.com:o/r.git#v1.0.27", "github.com/o/r",
                "www.github.com/o/r.git", "https://github.com/o/r?tab=readme-ov-file")) {
            assertEquals("o/r", NpmRegistry.repoFromUrl(url), "review fix: " + url);
        }
        for (String url : List.of("https://gitlab.com/o/r", "", "not a url", "https://github.com/o", "gitlab:o/r")) {
            assertNull(NpmRegistry.repoFromUrl(url), url);
        }
    }

    // ---------- lookups against a fake npm registry ----------

    private HttpServer server;
    private final List<String> requested = new CopyOnWriteArrayList<>();

    @AfterEach
    void stop() {
        if (server != null) server.stop(0);
    }

    private NpmRegistry fakeRegistry() throws Exception {
        Map<String, String> bodies = Map.of(
                "/express/latest", "{\"repository\":{\"type\":\"git\",\"url\":\"git+https://github.com/expressjs/express.git\"}}",
                "/@babel%2Fcore/latest", "{\"repository\":{\"url\":\"https://github.com/babel/babel.git\",\"directory\":\"packages/babel-core\"}}",
                "/@babel%2Fparser/latest", "{\"repository\":{\"url\":\"https://github.com/babel/babel.git\",\"directory\":\"packages/babel-parser\"}}",
                "/bare/latest", "{\"name\":\"bare\"}",
                "/lab/latest", "{\"repository\":\"https://gitlab.com/o/r\"}",
                "/strings/latest", "{\"repository\":\"github:o/strings\"}",
                "/request/latest", "{\"version\":\"2.88.2\",\"deprecated\":\"request has been deprecated\",\"repository\":\"https://github.com/request/request\"}");
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getRawPath();
            requested.add(path);
            int status = path.equals("/flaky/latest") ? 500 : bodies.containsKey(path) ? 200 : 404;
            byte[] bytes = bodies.getOrDefault(path, "{\"error\":\"nope\"}").getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        return new NpmRegistry("http://127.0.0.1:" + server.getAddress().getPort());
    }

    private static Map<String, String> reasons(Dependencies.Mapping m) {
        Map<String, String> out = new LinkedHashMap<>();
        for (Dependencies.Unmapped u : m.unmapped()) out.put(u.dependency().name(), u.reason());
        return out;
    }

    @Test
    void mapsEachKindOfPackage() throws Exception {
        NpmRegistry npm = fakeRegistry();
        Dependencies.Mapping m = npm.map(List.of(dep("express", "^4", false), dep("@babel/core", "^7", true),
                dep("gone", "1", false), dep("@babel/parser", "^7", true), dep("bare", "1", false),
                dep("lab", "1", false), dep("flaky", "1", false), dep("strings", "1", false)));
        assertEquals(List.of("expressjs/express", "babel/babel", "o/strings"), List.copyOf(m.repos().keySet()));
        assertEquals("@babel/core, @babel/parser (dev)", m.label("babel/babel"));
        assertEquals("express", m.label("expressjs/express"));
        assertEquals("", m.label("nobody/here"));
        assertEquals(Map.of("gone", "not found on npm", "bare", "no repository listed",
                "lab", "repository not on GitHub: gitlab.com", "flaky", "npm registry error: 500"), reasons(m));
        assertEquals(List.of("gone", "bare", "lab", "flaky"), List.copyOf(reasons(m).keySet()), "file order");
        assertEquals(8, m.packageCount());
        assertTrue(requested.contains("/@babel%2Fcore/latest"), "scoped names are sent as @scope%2Fname");
    }

    @Test
    void directSpecsSkipTheRegistry() throws Exception {
        NpmRegistry npm = fakeRegistry();
        Dependencies.Mapping m = npm.map(List.of(dep("x", "github:o/x", false), dep("y", "o/y#v1", false),
                dep("z", "git+https://github.com/o/z.git", false), dep("l", "file:../l", false),
                dep("w", "workspace:*", true), dep("t", "https://example.com/t.tgz", false),
                dep("g", "git+https://gitlab.com/o/g.git", false), dep("al", "npm:express@^4", false)));
        assertEquals(List.of("o/x", "o/y", "o/z", "expressjs/express"), List.copyOf(m.repos().keySet()));
        assertEquals("al", m.label("expressjs/express"));
        assertEquals(Map.of("l", "local or non-registry dependency", "w", "local or non-registry dependency",
                "t", "local or non-registry dependency", "g", "local or non-registry dependency"), reasons(m));
        assertEquals(List.of("/express/latest"), requested, "only the alias goes to the registry");
    }

    @Test
    void scopedAliasLooksUpTheRealName() throws Exception {
        NpmRegistry npm = fakeRegistry();
        Dependencies.Mapping m = npm.map(List.of(dep("core", "npm:@babel/core@7", false)));
        assertEquals(List.of("babel/babel"), List.copyOf(m.repos().keySet()));
        assertEquals(List.of("/@babel%2Fcore/latest"), requested);
    }

    @Test
    void pnpmCatalogSpecIsARegistryPackage() throws Exception {
        NpmRegistry npm = fakeRegistry();
        Dependencies.Mapping m = npm.map(List.of(dep("express", "catalog:", false), dep("@babel/core", "catalog:prod", true)));
        assertEquals(List.of("expressjs/express", "babel/babel"), List.copyOf(m.repos().keySet()));
        assertTrue(m.unmapped().isEmpty(), m.unmapped().toString());
    }

    @Test
    void unreachableRegistryMapsNothingAndThrowsNothing() throws Exception {
        NpmRegistry npm = new NpmRegistry("http://127.0.0.1:1");
        Dependencies.Mapping m = npm.map(List.of(dep("a", "1", false), dep("b", "2", true)));
        assertTrue(m.repos().isEmpty());
        assertEquals(2, m.unmapped().size());
        for (Dependencies.Unmapped u : m.unmapped()) {
            assertTrue(u.reason().startsWith("npm registry error:"), u.reason());
        }
    }

    @Test
    void uppercaseSchemeIsStillGitHub() {
        assertEquals("o/r", NpmRegistry.repoFromUrl("HTTPS://GitHub.com/o/r"));
        assertEquals("gitlab.com", NpmRegistry.hostOf("HTTPS://GitLab.com/o/r"));
    }

    @Test
    void invalidPackageNameIsExplained() throws Exception {
        NpmRegistry npm = fakeRegistry();
        Dependencies.Mapping m = npm.map(List.of(dep("bad name", "1", false), dep("express", "^4", false)));
        assertEquals(Map.of("bad name", "not a valid npm package name"), reasons(m));
        assertEquals(List.of("expressjs/express"), List.copyOf(m.repos().keySet()));
    }

    @Test
    void hostOfNonGitHub() {
        assertEquals("gitlab.com", NpmRegistry.hostOf("https://gitlab.com/o/r.git"));
        assertEquals("bitbucket.org", NpmRegistry.hostOf("git@bitbucket.org:o/r.git"));
        assertEquals("gitlab.com", NpmRegistry.hostOf("git+https://user@gitlab.com/o/r"));
        assertEquals("unknown", NpmRegistry.hostOf("???"));
    }
    @Test
    void newestVersionAndDeprecation() throws Exception {
        NpmRegistry r = fakeRegistry();
        Dependencies.Resolution res = r.resolve(new Dependencies.Dependency("request", "^2.88.0", false));
        assertEquals("request/request", res.repo());
        assertEquals("2.88.2", res.latest());
        assertEquals("deprecated: request has been deprecated", res.deprecated());
        Dependencies.Resolution plain = r.resolve(new Dependencies.Dependency("express", "^5", false));
        assertEquals(null, plain.latest());
        assertEquals(null, plain.deprecated());
    }
}
