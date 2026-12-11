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

/** Finding a Python package's GitHub repo through a fake PyPI. */
class PyPITest {

    private HttpServer server;
    private final Map<String, String> answers = new HashMap<>();
    private final List<String> requested = new CopyOnWriteArrayList<>();

    @AfterEach
    void stop() {
        if (server != null) server.stop(0);
    }

    private PyPI pypi() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            requested.add(path);
            String body = answers.get(path);
            int status = body == null ? 404 : body.equals("500") ? 500 : 200;
            byte[] bytes = (body == null || status == 500 ? "" : body).getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
            if (bytes.length > 0) exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        return new PyPI("http://127.0.0.1:" + server.getAddress().getPort());
    }

    /** projectUrls: JSON object text such as {"Source": "https://…"}, or "null". */
    private void pkg(String name, String projectUrls, String homePage) {
        answers.put("/pypi/" + name + "/json", "{\"info\": {\"name\": \"" + name + "\", \"project_urls\": " + projectUrls
                + ", \"home_page\": " + (homePage == null ? "null" : "\"" + homePage + "\"") + "}}");
    }

    private static Dependencies.Resolution resolve(PyPI p, String name) {
        return p.resolve(new Dependencies.Dependency(name, "", false));
    }

    @Test
    void labelledSourceFirst() throws Exception {
        PyPI p = pypi();
        pkg("requests", "{\"Documentation\": \"https://requests.readthedocs.io\", "
                + "\"Homepage\": \"https://github.com/wrong/home\", \"Source\": \"https://github.com/psf/requests\"}", null);
        assertEquals(Dependencies.Resolution.repo("psf/requests"), resolve(p, "requests"));
    }

    @Test
    void skipsNonRepoGitHubLinks() throws Exception {
        PyPI p = pypi();
        pkg("httpx", "{\"Funding\": \"https://github.com/sponsors/encode\", "
                + "\"Source code\": \"https://github.com/encode/httpx\"}", null);
        assertEquals("encode/httpx", resolve(p, "httpx").repo());
        pkg("only-sponsor", "{\"Repository\": \"https://github.com/sponsors/x\"}", null);
        assertEquals("no repository listed", resolve(p, "only-sponsor").reason());
    }

    @Test
    void codeOfConductIsNotTheSource() throws Exception {
        PyPI p = pypi();
        pkg("flask", "{\"Code of Conduct\": \"https://github.com/pallets/.github/blob/main/CODE_OF_CONDUCT.md\", "
                + "\"Source Code\": \"https://github.com/pallets/flask\"}", null);
        assertEquals("pallets/flask", resolve(p, "flask").repo());
        pkg("plain", "{\"Code\": \"https://github.com/o/plain\"}", null);
        assertEquals("o/plain", resolve(p, "plain").repo());
    }

    @Test
    void anyGitHubLinkThenHomepage() throws Exception {
        PyPI p = pypi();
        pkg("a", "{\"Docs\": \"https://a.example.com\", \"Changelog\": \"https://github.com/o/a/blob/main/CHANGES.md\"}", null);
        assertEquals("o/a", resolve(p, "a").repo());
        pkg("b", "null", "https://github.com/o/b");
        assertEquals("o/b", resolve(p, "b").repo());
        pkg("c", "{}", "https://github.com/o/c");
        assertEquals("o/c", resolve(p, "c").repo());
    }

    @Test
    void normalizesTheName() throws Exception {
        PyPI p = pypi();
        pkg("flask-login", "{\"Source\": \"https://github.com/maxcountryman/flask-login\"}", null);
        assertEquals("maxcountryman/flask-login", resolve(p, "Flask_Login").repo());
        assertEquals("maxcountryman/flask-login", resolve(p, "flask.login").repo());
        assertEquals(List.of("/pypi/flask-login/json", "/pypi/flask-login/json"), requested);
    }

    @Test
    void reasons() throws Exception {
        PyPI p = pypi();
        assertEquals("not found on PyPI", resolve(p, "gone").reason());
        pkg("bare", "null", null);
        assertEquals("no repository listed", resolve(p, "bare").reason());
        pkg("empty-home", "{}", "");
        assertEquals("no repository listed", resolve(p, "empty-home").reason());
        pkg("lab", "{\"Source\": \"https://gitlab.com/o/lab\", \"Home\": \"https://lab.example.com\"}", null);
        assertEquals("repository not on GitHub: gitlab.com", resolve(p, "lab").reason());
        answers.put("/pypi/broken/json", "500");
        assertEquals("PyPI error: 500", resolve(p, "broken").reason());
        answers.put("/pypi/garbled/json", "<html>");
        assertEquals("PyPI error: unreadable answer", resolve(p, "garbled").reason());

        Dependencies.Resolution offline = resolve(new PyPI("http://127.0.0.1:1"), "x");
        assertTrue(offline.reason().startsWith("PyPI error:"), offline.reason());
    }

    @Test
    void urlSpecNeedsNoLookup() throws Exception {
        PyPI p = pypi();
        assertEquals("psf/black", p.resolve(new Dependencies.Dependency("black",
                "git+https://github.com/psf/black@24.1.0#egg=black", false)).repo());
        assertEquals(List.of(), requested);
    }

    @Test
    void gitHubOrgLink() throws Exception {
        PyPI p = pypi();
        pkg("org-only", "{\"Source\": \"https://github.com/org\"}", null);
        assertEquals("GitHub link isn't a repo: https://github.com/org", resolve(p, "org-only").reason());
    }
    @Test
    void newestVersion() throws Exception {
        PyPI p = pypi();
        answers.put("/pypi/requests/json", "{\"info\": {\"name\": \"requests\", \"version\": \"2.32.3\", \"project_urls\": {\"Source\": \"https://github.com/psf/requests\"}}}");
        Dependencies.Resolution r = resolve(p, "requests");
        assertEquals("psf/requests", r.repo());
        assertEquals("2.32.3", r.latest());
        assertEquals(null, r.deprecated());
    }
}
