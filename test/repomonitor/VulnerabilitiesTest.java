package repomonitor;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VulnerabilitiesTest {

    private HttpServer server;
    final List<String> bodies = new CopyOnWriteArrayList<>();

    @AfterEach
    void stop() {
        if (server != null) server.stop(0);
    }

    /** A fake OSV.dev: answer(requestBody) gives the response body, or "500" for a server error. */
    Vulnerabilities osv(Function<String, String> answer) throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/querybatch", exchange -> {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            bodies.add(body);
            String out = answer.apply(body);
            int status = out.equals("500") ? 500 : 200;
            byte[] bytes = (status == 500 ? "" : out).getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
            if (bytes.length > 0) exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        return new Vulnerabilities("http://127.0.0.1:" + server.getAddress().getPort());
    }

    /** An answer with as many results as the request has queries, each with the given IDs. */
    static String results(String body, String... ids) {
        int n = body.split("\\{\"package\"", -1).length - 1;
        StringBuilder sb = new StringBuilder("{\"results\": [");
        for (int i = 0; i < n; i++) {
            if (i > 0) sb.append(", ");
            sb.append(ids.length == 0 ? "{}" : "{\"vulns\": [" + String.join(", ",
                    java.util.Arrays.stream(ids).map(id -> "{\"id\": \"" + id + "\", \"modified\": \"2026-01-01T00:00:00Z\"}").toList()) + "]}");
        }
        return sb.append("]}").toString();
    }

    @Test
    void sendsOsvEcosystemNames() throws Exception {
        Vulnerabilities v = osv(b -> results(b));
        v.ids(List.of(new Vulnerabilities.Query("pypi", "requests", "2.31.0"), new Vulnerabilities.Query("pub", "http", "1.2.0"),
                new Vulnerabilities.Query("cargo", "serde", "1.0.0"), new Vulnerabilities.Query("maven", "org.a:b", "1.0"),
                new Vulnerabilities.Query("npm", "@babel/core", "7.0.0"), new Vulnerabilities.Query("go", "golang.org/x/net", "v0.1.0"),
                new Vulnerabilities.Query("rubygems", "rails", "7.1.0"), new Vulnerabilities.Query("packagist", "a/b", "v1.0.0"),
                new Vulnerabilities.Query("nuget", "Serilog", "4.2.0")));
        String body = bodies.get(0).replace(" ", "");
        for (String part : List.of("\"ecosystem\":\"PyPI\"", "\"ecosystem\":\"Pub\"", "\"ecosystem\":\"crates.io\"",
                "{\"name\":\"org.a:b\",\"ecosystem\":\"Maven\"}", "\"ecosystem\":\"npm\"", "\"ecosystem\":\"Go\"",
                "\"ecosystem\":\"RubyGems\"", "\"ecosystem\":\"Packagist\"", "\"ecosystem\":\"NuGet\"", "\"version\":\"2.31.0\"")) {
            assertTrue(body.contains(part), part + " in " + body);
        }
    }

    @Test
    void idsInQueryOrder() throws Exception {
        Vulnerabilities v = osv(b -> "{\"results\": [{\"vulns\": [{\"id\": \"GHSA-1\"}, {\"id\": \"CVE-2\"}]}, {}]}");
        assertEquals(List.of(List.of("GHSA-1", "CVE-2"), List.of()),
                v.ids(List.of(new Vulnerabilities.Query("npm", "a", "1.0.0"), new Vulnerabilities.Query("npm", "b", "1.0.0"))));
    }

    @Test
    void batchesOf1000() throws Exception {
        Vulnerabilities v = osv(b -> results(b, "X-1"));
        List<Vulnerabilities.Query> many = new ArrayList<>();
        for (int i = 0; i < 2500; i++) many.add(new Vulnerabilities.Query("npm", "p" + i, "1.0.0"));
        List<List<String>> ids = v.ids(many);
        assertEquals(3, bodies.size());
        assertEquals(2500, ids.size());
        assertEquals(List.of("X-1"), ids.get(2499));
    }

    @Test
    void serverErrorThrows() throws Exception {
        Vulnerabilities v = osv(b -> "500");
        IOException e = assertThrows(IOException.class, () -> v.ids(List.of(new Vulnerabilities.Query("npm", "a", "1.0.0"))));
        assertEquals("OSV.dev answered 500", e.getMessage());
    }

    @Test
    void garbledThrows() throws Exception {
        Vulnerabilities v = osv(b -> "<html>");
        IOException e = assertThrows(IOException.class, () -> v.ids(List.of(new Vulnerabilities.Query("npm", "a", "1.0.0"))));
        assertEquals("unreadable answer from OSV.dev", e.getMessage());
        Vulnerabilities short_ = osv(b -> "{\"results\": []}");
        assertThrows(IOException.class, () -> short_.ids(List.of(new Vulnerabilities.Query("npm", "a", "1.0.0"))));
    }

    @Test
    void emptyListNoRequest() throws Exception {
        Vulnerabilities v = osv(b -> results(b));
        assertEquals(List.of(), v.ids(List.of()));
        assertEquals(List.of(), bodies);
    }

    private static void pinned(String ecosystem, String spec, String expected) {
        assertEquals(expected, Vulnerabilities.pinned(ecosystem, spec), ecosystem + " " + spec);
    }

    @Test
    void pinnedRules() {
        pinned("maven", "2.14.1", "2.14.1");
        pinned("maven", "[1.0,2.0)", null);
        pinned("maven", "${log4j.version}", null);
        pinned("maven", "1.+", null);
        pinned("nuget", "13.0.3", "13.0.3");
        pinned("nuget", "[1.0,)", null);
        pinned("go", "v1.2.3", "v1.2.3");
        pinned("pypi", "==2.31.0", "2.31.0");
        pinned("pypi", "== 2.31.0", "2.31.0");
        pinned("pypi", "===1", null);
        pinned("pypi", "==1.*", null);
        pinned("pypi", ">=1", null);
        pinned("npm", "4.17.15", "4.17.15");
        pinned("npm", "^4.17.15", null);
        pinned("npm", "v1.0.0", null);
        pinned("npm", "1.0.0-beta.1", "1.0.0-beta.1");
        pinned("packagist", "v1.2.3", "v1.2.3");
        pinned("packagist", "1.2.3", "1.2.3");
        pinned("packagist", "^1.2", null);
        pinned("pub", "1.2.0", "1.2.0");
        pinned("pub", "^1.2.0", null);
        pinned("cargo", "=1.0.0", "1.0.0");
        pinned("cargo", "1.0.0", null);
        pinned("rubygems", "= 7.1.0", "7.1.0");
        pinned("rubygems", "7.1.0", "7.1.0");
        pinned("rubygems", "~> 7.1", null);
        for (String eco : new String[] {"maven", "nuget", "go", "pypi", "npm", "packagist", "pub", "cargo", "rubygems"}) {
            pinned(eco, "", null);
        }
    }
    // --- warnings on a mapping ---

    private static Dependencies.Dependency dep(String name, String spec) {
        return new Dependencies.Dependency(name, spec, false);
    }

    private static Dependencies.Mapping mapped(Map<Dependencies.Dependency, Dependencies.Resolution> facts) {
        Map<String, List<Dependencies.Dependency>> repos = new LinkedHashMap<>();
        List<Dependencies.Unmapped> unmapped = new ArrayList<>();
        facts.forEach((d, r) -> {
            if (r.repo() != null) repos.computeIfAbsent(r.repo(), k -> new ArrayList<>()).add(d);
            else unmapped.add(new Dependencies.Unmapped(d, r.reason()));
        });
        return new Dependencies.Mapping(repos, unmapped);
    }

    /** Answers each query with "ID-<name>-<version>", or nothing when the version is "clean". */
    private static String perQuery(String body) {
        StringBuilder sb = new StringBuilder("{\"results\": [");
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("\"name\": \"([^\"]+)\"[^}]*}, \"version\": \"([^\"]+)\"").matcher(body);
        boolean first = true;
        while (m.find()) {
            if (!first) sb.append(", ");
            first = false;
            sb.append(m.group(2).equals("clean") ? "{}" : "{\"vulns\": [{\"id\": \"ID-" + m.group(1) + "-" + m.group(2) + "\"}]}");
        }
        return sb.append("]}").toString();
    }

    @Test
    void deprecationBecomesWarning() throws Exception {
        Vulnerabilities v = osv(VulnerabilitiesTest::perQuery);
        Dependencies.Dependency request = dep("request", "^2.88.0");
        Map<Dependencies.Dependency, Dependencies.Resolution> facts = new LinkedHashMap<>();
        facts.put(request, Dependencies.Resolution.repo("request/request").with("clean", "deprecated: use got"));
        Dependencies.Mapping m = Vulnerabilities.annotate("npm", mapped(facts), facts, v);
        assertEquals(List.of("deprecated: use got"), m.warnings(request));
        assertEquals(null, m.vulnerabilityNote());
    }

    @Test
    void pinnedAndNewestWarnings() throws Exception {
        Vulnerabilities v = osv(VulnerabilitiesTest::perQuery);
        Dependencies.Dependency lodash = dep("lodash", "4.17.15");
        Dependencies.Dependency ranged = dep("ranged", "^1.0.0");
        Map<Dependencies.Dependency, Dependencies.Resolution> facts = new LinkedHashMap<>();
        facts.put(lodash, Dependencies.Resolution.repo("lodash/lodash").with("4.17.21", null));
        facts.put(ranged, Dependencies.Resolution.repo("o/ranged").with("1.2.0", null));
        Dependencies.Mapping m = Vulnerabilities.annotate("npm", mapped(facts), facts, v);
        assertEquals(List.of("1 known vulnerability in pinned 4.17.15: ID-lodash-4.17.15",
                "1 vulnerability unfixed in the newest release 4.17.21: ID-lodash-4.17.21"), m.warnings(lodash));
        assertEquals(List.of("1 vulnerability unfixed in the newest release 1.2.0: ID-ranged-1.2.0"), m.warnings(ranged));
    }

    @Test
    void pluralAndCleanVersions() throws Exception {
        Vulnerabilities v = osv(b -> "{\"results\": [{\"vulns\": [{\"id\": \"A-1\"}, {\"id\": \"B-2\"}]}, {}]}");
        Dependencies.Dependency d = dep("x", "1.0.0");
        Map<Dependencies.Dependency, Dependencies.Resolution> facts = Map.of(d,
                Dependencies.Resolution.repo("o/x").with("2.0.0", null));
        Dependencies.Mapping m = Vulnerabilities.annotate("npm", mapped(facts), facts, v);
        assertEquals(List.of("2 known vulnerabilities in pinned 1.0.0: A-1, B-2"), m.warnings(d));
    }

    @Test
    void pinnedEqualsNewestShowsOnce() throws Exception {
        Vulnerabilities v = osv(VulnerabilitiesTest::perQuery);
        Dependencies.Dependency d = dep("a/b", "v1.2.3");
        Map<Dependencies.Dependency, Dependencies.Resolution> facts = Map.of(d,
                Dependencies.Resolution.repo("o/b").with("1.2.3", null));
        Dependencies.Mapping m = Vulnerabilities.annotate("packagist", mapped(facts), facts, v);
        assertEquals(List.of("1 known vulnerability in pinned v1.2.3: ID-a/b-v1.2.3"), m.warnings(d));
        assertEquals(1, bodies.get(0).split("\\{\"package\"", -1).length - 1);
    }

    @Test
    void unmappedPackagesGetWarnings() throws Exception {
        Vulnerabilities v = osv(VulnerabilitiesTest::perQuery);
        Dependencies.Dependency d = dep("gone", "1.0.0");
        Map<Dependencies.Dependency, Dependencies.Resolution> facts = Map.of(d,
                Dependencies.Resolution.none("no repository listed").with(null, "deprecated: gone"));
        Dependencies.Mapping m = Vulnerabilities.annotate("npm", mapped(facts), facts, v);
        assertEquals(List.of("deprecated: gone", "1 known vulnerability in pinned 1.0.0: ID-gone-1.0.0"), m.warnings(d));
        assertEquals(1, m.unmapped().size());
    }

    @Test
    void osvFailureBecomesNote() throws Exception {
        Vulnerabilities v = osv(b -> "500");
        Dependencies.Dependency d = dep("request", "2.88.0");
        Map<Dependencies.Dependency, Dependencies.Resolution> facts = Map.of(d,
                Dependencies.Resolution.repo("request/request").with("2.88.2", "deprecated: old"));
        Dependencies.Mapping before = mapped(facts);
        Dependencies.Mapping m = Vulnerabilities.annotate("npm", before, facts, v);
        assertEquals("vulnerability check failed: OSV.dev answered 500", m.vulnerabilityNote());
        assertEquals(List.of("deprecated: old"), m.warnings(d));
        assertEquals(before.repos(), m.repos());
        assertEquals(before.unmapped(), m.unmapped());
        assertTrue(!m.vulnerabilityNote().contains("error: "));
    }

    @Test
    void noVersionsNoQuery() throws Exception {
        Vulnerabilities v = osv(VulnerabilitiesTest::perQuery);
        Dependencies.Dependency d = dep("github.com/o/r", "");
        Map<Dependencies.Dependency, Dependencies.Resolution> facts = Map.of(d, Dependencies.Resolution.repo("o/r"));
        Dependencies.Mapping m = Vulnerabilities.annotate("go", mapped(facts), facts, v);
        assertEquals(List.of(), m.warnings(d));
        assertEquals(List.of(), bodies);
        assertEquals(null, m.vulnerabilityNote());
    }

    @Test
    void warningsForRepoPerPackage() {
        Dependencies.Dependency core = dep("@babel/core", "^7");
        Dependencies.Dependency parser = dep("@babel/parser", "^7");
        Dependencies.Dependency solo = dep("solo", "^1");
        Map<String, List<Dependencies.Dependency>> repos = new LinkedHashMap<>();
        repos.put("babel/babel", List.of(core, parser));
        repos.put("o/solo", List.of(solo));
        repos.put("o/quiet", List.of(dep("quiet", "1")));
        Dependencies.Mapping m = new Dependencies.Mapping(repos, List.of(),
                Map.of(core, List.of("deprecated: x", "1 vulnerability unfixed in the newest release 7.1.0: A-1"),
                        parser, List.of("deprecated: y"), solo, List.of("discontinued")), null);
        assertEquals("@babel/core: deprecated: x; 1 vulnerability unfixed in the newest release 7.1.0: A-1 | @babel/parser: deprecated: y",
                m.warningsFor("babel/babel"));
        assertEquals("discontinued", m.warningsFor("o/solo"));
        assertEquals("", m.warningsFor("o/quiet"));
        assertEquals("", m.warningsFor("not/there"));
    }
    @Test
    void partialVersionsAreRangesInNpmAndCargo() {
        pinned("npm", "4.17", null);       // npm reads it as 4.17.x
        pinned("npm", "4", null);
        pinned("cargo", "=1.2", null);     // Cargo reads it as >=1.2.0, <1.3.0
        pinned("cargo", "=1.2.3", "1.2.3");
        pinned("pypi", "==2.0", "2.0");    // exact in Python, Maven, Composer and Ruby
        pinned("maven", "13.0", "13.0");
    }

    private static LockFiles.Lock lock(Map<String, String> direct, LockFiles.Locked... transitive) {
        return new LockFiles.Lock("package-lock.json", direct, List.of(transitive), null);
    }

    @Test
    void lockedReplacesPinned() throws Exception {
        Vulnerabilities v = osv(VulnerabilitiesTest::perQuery);
        Dependencies.Dependency lodash = dep("lodash", "4.17.15");
        Dependencies.Dependency ranged = dep("ranged", "^1.0.0");
        Map<Dependencies.Dependency, Dependencies.Resolution> facts = new LinkedHashMap<>();
        facts.put(lodash, Dependencies.Resolution.repo("lodash/lodash").with("clean", null));
        facts.put(ranged, Dependencies.Resolution.repo("o/ranged").with("clean", null));
        Dependencies.Mapping m = Vulnerabilities.annotate("npm", mapped(facts), facts,
                lock(Map.of("lodash", "4.17.20", "ranged", "1.1.0")), v);
        assertEquals(List.of("1 known vulnerability in locked 4.17.20: ID-lodash-4.17.20"), m.warnings(lodash));
        assertEquals(List.of("1 known vulnerability in locked 1.1.0: ID-ranged-1.1.0"), m.warnings(ranged));
        assertTrue(!bodies.get(0).contains("4.17.15"), bodies.get(0));
    }

    @Test
    void lockedEqualsNewestOnce() throws Exception {
        Vulnerabilities v = osv(VulnerabilitiesTest::perQuery);
        Dependencies.Dependency d = dep("x", "^1.0.0");
        Map<Dependencies.Dependency, Dependencies.Resolution> facts = Map.of(d, Dependencies.Resolution.repo("o/x").with("1.2.0", null));
        Dependencies.Mapping m = Vulnerabilities.annotate("npm", mapped(facts), facts, lock(Map.of("x", "1.2.0")), v);
        assertEquals(List.of("1 known vulnerability in locked 1.2.0: ID-x-1.2.0"), m.warnings(d));
    }

    @Test
    void missingFromLockFallsBackToPinned() throws Exception {
        Vulnerabilities v = osv(VulnerabilitiesTest::perQuery);
        Dependencies.Dependency d = dep("x", "1.0.0");
        Map<Dependencies.Dependency, Dependencies.Resolution> facts = Map.of(d, Dependencies.Resolution.repo("o/x").with("clean", null));
        Dependencies.Mapping m = Vulnerabilities.annotate("npm", mapped(facts), facts, lock(Map.of()), v);
        assertEquals(List.of("1 known vulnerability in pinned 1.0.0: ID-x-1.0.0"), m.warnings(d));
    }

    @Test
    void transitiveFindingsSorted() throws Exception {
        Vulnerabilities v = osv(b -> {
            String r = perQuery(b);
            return r.replace("{\"id\": \"ID-zeta-1.0.0\"}", "{\"id\": \"ID-zeta-1.0.0\"}, {\"id\": \"Z-2\"}");
        });
        LockFiles.Locked qs = new LockFiles.Locked("qs", "6.5.2", List.of("express"), false);
        LockFiles.Locked zeta = new LockFiles.Locked("zeta", "1.0.0", List.of("a"), true);
        LockFiles.Locked clean = new LockFiles.Locked("ok", "clean", List.of("a"), false);
        Map<Dependencies.Dependency, Dependencies.Resolution> facts = new LinkedHashMap<>();
        Dependencies.Mapping m = Vulnerabilities.annotate("npm", mapped(facts), facts, lock(Map.of(), qs, clean, zeta), v);
        assertEquals(List.of(new Dependencies.Vulnerable(zeta, List.of("ID-zeta-1.0.0", "Z-2")),
                new Dependencies.Vulnerable(qs, List.of("ID-qs-6.5.2"))), m.transitive());
        assertEquals("package-lock.json", m.lock().file());
    }

    @Test
    void osvFailureNoTransitive() throws Exception {
        Vulnerabilities v = osv(b -> "500");
        LockFiles.Locked qs = new LockFiles.Locked("qs", "6.5.2", List.of("express"), false);
        Map<Dependencies.Dependency, Dependencies.Resolution> facts = new LinkedHashMap<>();
        Dependencies.Mapping m = Vulnerabilities.annotate("npm", mapped(facts), facts, lock(Map.of(), qs), v);
        assertEquals(List.of(), m.transitive());
        assertEquals("vulnerability check failed for the packages your dependencies pull in: OSV.dev answered 500", m.vulnerabilityNote());
    }

    @Test
    void pulledInFailureKeepsDirect() throws Exception {
        Vulnerabilities v = osv(b -> b.contains("\"qs\"") ? "500" : perQuery(b));
        Dependencies.Dependency express = dep("express", "^4.18.0");
        Map<Dependencies.Dependency, Dependencies.Resolution> facts = new LinkedHashMap<>();
        facts.put(express, Dependencies.Resolution.repo("expressjs/express").with("clean", null));
        LockFiles.Locked qs = new LockFiles.Locked("qs", "6.5.2", List.of("express"), false);
        Dependencies.Mapping m = Vulnerabilities.annotate("npm", mapped(facts), facts, lock(Map.of("express", "4.18.2"), qs), v);
        assertEquals(List.of("1 known vulnerability in locked 4.18.2: ID-express-4.18.2"), m.warnings(express));
        assertEquals(List.of(), m.transitive());
        assertEquals("vulnerability check failed for the packages your dependencies pull in: OSV.dev answered 500", m.vulnerabilityNote());
    }

    @Test
    void directFailureAsToday() throws Exception {
        Vulnerabilities v = osv(b -> "500");
        Dependencies.Dependency express = dep("express", "^4.18.0");
        Map<Dependencies.Dependency, Dependencies.Resolution> facts = new LinkedHashMap<>();
        facts.put(express, Dependencies.Resolution.repo("expressjs/express").with("clean", null));
        LockFiles.Locked qs = new LockFiles.Locked("qs", "6.5.2", List.of("express"), false);
        Dependencies.Mapping m = Vulnerabilities.annotate("npm", mapped(facts), facts, lock(Map.of("express", "4.18.2"), qs), v);
        assertEquals(List.of(), m.warnings(express));
        assertEquals(List.of(), m.transitive());
        assertEquals("vulnerability check failed: OSV.dev answered 500", m.vulnerabilityNote());
    }

    @Test
    void warningLinesOnePerWarning() {
        Dependencies.Dependency core = dep("@babel/core", "^7");
        Dependencies.Dependency parser = dep("@babel/parser", "^7");
        Map<String, List<Dependencies.Dependency>> repos = new LinkedHashMap<>();
        repos.put("babel/babel", List.of(core, parser));
        repos.put("o/quiet", List.of(dep("quiet", "1")));
        Dependencies.Mapping m = new Dependencies.Mapping(repos, List.of(),
                Map.of(core, List.of("deprecated: use x; or y", "1 vulnerability unfixed in the newest release 7.1.0: A-1"),
                        parser, List.of("deprecated: y")), null);
        assertEquals(List.of("@babel/core: deprecated: use x; or y", "@babel/core: 1 vulnerability unfixed in the newest release 7.1.0: A-1",
                "@babel/parser: deprecated: y"), m.warningLines("babel/babel"));
        assertEquals(List.of(), m.warningLines("o/quiet"));
    }

    @Test
    void warningLinesFromStoredText() {
        assertEquals(List.of("a: deprecated: use x; or y", "b: z"), Dependencies.warningLines("a: deprecated: use x; or y | b: z"));
        assertEquals(List.of(), Dependencies.warningLines(""));
    }
}
