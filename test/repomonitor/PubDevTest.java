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

/** Finding a Dart package's GitHub repo through a fake pub.dev. */
class PubDevTest {

    private HttpServer server;
    private final Map<String, String> answers = new HashMap<>();
    private final List<String> requested = new CopyOnWriteArrayList<>();
    private final List<String> agents = new CopyOnWriteArrayList<>();

    @AfterEach
    void stop() {
        if (server != null) server.stop(0);
    }

    private PubDev pub() throws Exception {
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
        return new PubDev("http://127.0.0.1:" + server.getAddress().getPort());
    }

    /** A package whose newest pubspec has the given JSON members, e.g. "\"homepage\": \"https://…\"". */
    private void pkg(String name, String members) {
        answers.put("/api/packages/" + name, "{\"name\": \"" + name + "\", \"latest\": {\"version\": \"2.0.0\", \"pubspec\": {\"name\": \""
                + name + "\"" + (members.isEmpty() ? "" : ", " + members) + "}}, \"versions\": []}");
    }

    private static Dependencies.Resolution resolve(PubDev p, String name) {
        return p.resolve(new Dependencies.Dependency(name, "^1.0.0", false));
    }

    @Test
    void repositoryFirst() throws Exception {
        PubDev p = pub();
        pkg("http", "\"homepage\": \"https://github.com/wrong/home\", \"repository\": \"https://github.com/dart-lang/http\"");
        assertEquals("dart-lang/http", (resolve(p, "http")).repo());
        assertEquals(List.of("/api/packages/http"), requested);
        assertTrue(agents.get(0).startsWith("repo-health-monitor"), agents.get(0));
    }

    @Test
    void subfolderLinkTrimmed() throws Exception {
        PubDev p = pub();
        pkg("http", "\"repository\": \"https://github.com/dart-lang/http/tree/master/pkgs/http\"");
        assertEquals("dart-lang/http", resolve(p, "http").repo());
    }

    @Test
    void homepageThenIssueTracker() throws Exception {
        PubDev p = pub();
        pkg("a", "\"homepage\": \"https://github.com/o/a\"");
        pkg("b", "\"homepage\": \"https://b.dev\", \"issue_tracker\": \"https://github.com/o/b/issues\"");
        assertEquals("o/a", resolve(p, "a").repo());
        assertEquals("o/b", resolve(p, "b").repo());
    }

    @Test
    void reasons() throws Exception {
        PubDev p = pub();
        assertEquals("not found on pub.dev", resolve(p, "missing").reason());
        answers.put("/api/packages/broken", "500");
        assertEquals("pub.dev error: 500", resolve(p, "broken").reason());
        answers.put("/api/packages/garbled", "<html>");
        assertEquals("pub.dev error: unreadable answer", resolve(p, "garbled").reason());
        pkg("lab", "\"repository\": \"https://gitlab.com/o/lab\"");
        assertEquals("repository not on GitHub: gitlab.com", resolve(p, "lab").reason());
        pkg("bare", "");
        assertEquals("no repository listed", resolve(p, "bare").reason());
        pkg("num", "\"repository\": 7, \"homepage\": \"https://github.com/o/num\"");
        assertEquals("o/num", resolve(p, "num").repo());
    }

    @Test
    void badNameNoRequest() throws Exception {
        PubDev p = pub();
        assertEquals("not found on pub.dev", resolve(p, "../x").reason());
        assertEquals("not found on pub.dev", resolve(p, "a/b").reason());
        assertEquals(List.of(), requested);
    }

    @Test
    void gitHubSpecNeedsNoLookup() throws Exception {
        PubDev p = pub();
        assertEquals("o/a", (p.resolve(new Dependencies.Dependency("a", "https://github.com/o/a.git", false))).repo());
        assertEquals(List.of(), requested);
    }
    @Test
    void answerWithoutLatest() throws Exception {
        PubDev p = pub();
        answers.put("/api/packages/odd", "{\"name\": \"odd\", \"versions\": []}");
        assertEquals("no repository listed", resolve(p, "odd").reason());
    }

    @Test
    void upperCaseNameIsLookedUpLowerCase() throws Exception {
        PubDev p = pub();
        pkg("http", "\"repository\": \"https://github.com/dart-lang/http\"");
        assertEquals("dart-lang/http", resolve(p, "HTTP").repo());
        assertEquals(List.of("/api/packages/http"), requested);
    }
    @Test
    void newestVersionAndDiscontinued() throws Exception {
        PubDev p = pub();
        pkg("http", "\"repository\": \"https://github.com/dart-lang/http\"");
        answers.put("/api/packages/old", "{\"name\": \"old\", \"isDiscontinued\": true, \"latest\": {\"version\": \"0.7.7\", \"pubspec\": {\"repository\": \"https://github.com/o/old\"}}}");
        answers.put("/api/packages/gone", "{\"name\": \"gone\", \"isDiscontinued\": true, \"replacedBy\": \"gone_plus\", \"latest\": {\"version\": \"1.0.0\", \"pubspec\": {}}}");
        Dependencies.Resolution http = resolve(p, "http");
        assertEquals("2.0.0", http.latest());
        assertEquals(null, http.deprecated());
        assertEquals("discontinued", resolve(p, "old").deprecated());
        Dependencies.Resolution gone = resolve(p, "gone");
        assertEquals("no repository listed", gone.reason());
        assertEquals("discontinued; use gone_plus instead", gone.deprecated());
    }
}
