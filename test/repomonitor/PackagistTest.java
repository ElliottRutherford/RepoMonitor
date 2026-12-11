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
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Finding a Composer package's GitHub repo through a fake Packagist. */
class PackagistTest {

    private HttpServer server;
    private final Map<String, String> answers = new HashMap<>();
    private final List<String> requested = new CopyOnWriteArrayList<>();
    private final List<String> agents = new CopyOnWriteArrayList<>();

    @AfterEach
    void stop() {
        if (server != null) server.stop(0);
    }

    private Packagist packagist() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Executors.newCachedThreadPool());
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            requested.add(path);
            agents.add(exchange.getRequestHeaders().getFirst("User-Agent"));
            String body = answers.get(path);
            int status = body == null ? 404 : body.equals("500") ? 500 : 200;
            byte[] bytes = (body == null || status == 500 ? "" : body).getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
            if (bytes.length > 0) exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        return new Packagist("http://127.0.0.1:" + server.getAddress().getPort());
    }

    /** A package whose newest version has the given JSON members, e.g. "\"homepage\": \"https://…\"". */
    private void pkg(String name, String members) {
        answers.put("/p2/" + name + ".json", "{\"packages\": {\"" + name + "\": [{\"name\": \"" + name + "\", \"version\": \"2.0.0\""
                + (members.isEmpty() ? "" : ", " + members) + "}, {\"version\": \"1.0.0\", \"source\": {\"url\": \"https://github.com/old/one\"}}]}}");
    }

    private static Dependencies.Resolution resolve(Packagist p, String name) {
        return p.resolve(new Dependencies.Dependency(name, "^1", false));
    }

    @Test
    void sourceUrl() throws Exception {
        Packagist p = packagist();
        pkg("monolog/monolog", "\"source\": {\"type\": \"git\", \"url\": \"https://github.com/Seldaek/monolog.git\"}");
        assertEquals("Seldaek/monolog", (resolve(p, "monolog/monolog")).repo());
        assertEquals(List.of("/p2/monolog/monolog.json"), requested);
        assertEquals(List.of(CratesIo.USER_AGENT), agents);
    }

    @Test
    void sshSourceUrl() throws Exception {
        Packagist p = packagist();
        pkg("o/r", "\"source\": {\"url\": \"git@github.com:o/r.git\"}");
        assertEquals("o/r", (resolve(p, "o/r")).repo());
    }

    @Test
    void fallsBackToSupportThenHomepage() throws Exception {
        Packagist p = packagist();
        pkg("o/s", "\"dist\": {\"url\": \"https://x\"}, \"support\": {\"source\": \"https://github.com/o/s/tree/1.0\"}");
        pkg("o/h", "\"homepage\": \"https://github.com/o/h\"");
        assertEquals("o/s", (resolve(p, "o/s")).repo());
        assertEquals("o/h", (resolve(p, "o/h")).repo());
    }

    @Test
    void notGitHub() throws Exception {
        Packagist p = packagist();
        pkg("o/g", "\"source\": {\"url\": \"https://gitlab.com/o/r.git\"}");
        pkg("o/n", "");
        assertEquals("repository not on GitHub: gitlab.com", resolve(p, "o/g").reason());
        assertEquals("no repository listed", resolve(p, "o/n").reason());
    }

    @Test
    void notFound() throws Exception {
        Packagist p = packagist();
        assertEquals("not found on Packagist", resolve(p, "no/pe").reason());
        requested.clear();
        assertEquals("not found on Packagist", resolve(p, "noslash").reason());
        assertEquals("not found on Packagist", resolve(p, "a/b c").reason());
        assertEquals(List.of(), requested);
    }

    @Test
    void errorsAreLookupErrors() throws Exception {
        Packagist p = packagist();
        answers.put("/p2/o/down.json", "500");
        answers.put("/p2/o/junk.json", "not json");
        for (Dependencies.Resolution r : List.of(resolve(p, "o/down"), resolve(p, "o/junk"),
                resolve(new Packagist("http://127.0.0.1:1"), "o/x"))) {
            assertTrue(r.reason().startsWith("Packagist error: "), r.reason());
            assertTrue(Dependencies.lookupFailed(new Dependencies.Unmapped(new Dependencies.Dependency("x", "", false), r.reason())));
        }
    }

    @Test
    void devOnlyPackagesUseTheDevFile() throws Exception {
        Packagist p = packagist();
        answers.put("/p2/roave/security-advisories.json", "{\"packages\": {\"roave/security-advisories\": []}}");
        answers.put("/p2/roave/security-advisories~dev.json", "{\"packages\": {\"roave/security-advisories\": "
                + "[{\"version\": \"dev-latest\", \"source\": {\"url\": \"https://github.com/Roave/SecurityAdvisories.git\"}}]}}");
        assertEquals("Roave/SecurityAdvisories", (resolve(p, "roave/security-advisories")).repo());
        assertEquals(List.of("/p2/roave/security-advisories.json", "/p2/roave/security-advisories~dev.json"), requested);
    }

    @Test
    void oddLinksGiveAccurateReasons() throws Exception {
        Packagist p = packagist();
        pkg("o/num", "\"source\": {\"url\": 5}");
        pkg("o/sup", "\"support\": {\"source\": \"https://gitlab.com/o/sup\"}");
        pkg("o/org", "\"source\": {\"url\": \"https://github.com/o\"}");
        assertEquals("no repository listed", resolve(p, "o/num").reason());
        assertEquals("repository not on GitHub: gitlab.com", resolve(p, "o/sup").reason());
        assertEquals("GitHub link isn't a repo: https://github.com/o", resolve(p, "o/org").reason());
    }
    @Test
    void newestVersionAndAbandoned() throws Exception {
        Packagist p = packagist();
        pkg("o/live", "\"source\": {\"url\": \"https://github.com/o/live\"}");
        pkg("o/gone", "\"abandoned\": true, \"source\": {\"url\": \"https://github.com/o/gone\"}");
        pkg("o/moved", "\"abandoned\": \"symfony/mailer\", \"source\": {\"url\": \"https://github.com/o/moved\"}");
        Dependencies.Resolution live = resolve(p, "o/live");
        assertEquals("2.0.0", live.latest());
        assertEquals(null, live.deprecated());
        assertEquals("abandoned", resolve(p, "o/gone").deprecated());
        assertEquals("abandoned: use symfony/mailer instead", resolve(p, "o/moved").deprecated());
    }
}
