package repomonitor;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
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
}
