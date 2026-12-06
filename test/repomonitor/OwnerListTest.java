package repomonitor;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** Expanding owner/* against a fake GitHub: user fallback, paging, and skipping forks and archived repos. */
class OwnerListTest {

    private HttpServer server;

    @AfterEach
    void stop() {
        if (server != null) server.stop(0);
    }

    /** "someone" is a user (not an org) with two pages of repos; "nobody" does not exist. */
    private GitHubClient fakeGitHub() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        String base = "http://127.0.0.1:" + server.getAddress().getPort();
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            String query = String.valueOf(exchange.getRequestURI().getQuery());
            int status = 200;
            String body;
            if (path.equals("/users/someone/repos") && !query.contains("page=2")) {
                exchange.getResponseHeaders().add("link",
                        "<" + base + "/users/someone/repos?type=owner&per_page=100&page=2>; rel=\"next\", "
                        + "<" + base + "/users/someone/repos?type=owner&per_page=100&page=2>; rel=\"last\"");
                body = "[{\"full_name\": \"someone/zeta\"}, {\"full_name\": \"someone/copy\", \"fork\": true}]";
            } else if (path.equals("/users/someone/repos")) {
                body = "[{\"full_name\": \"someone/Alpha\"}, {\"full_name\": \"someone/old\", \"archived\": true}]";
            } else {
                status = 404;   // /orgs/*, /users/nobody/repos
                body = "{\"message\": \"Not Found\"}";
            }
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        return new GitHubClient("", base);
    }

    @Test
    void followsEveryPageOfAUser() throws Exception {
        GitHubClient github = fakeGitHub();
        assertEquals(List.of("someone/Alpha", "someone/zeta"), github.listOwnerRepos("someone", false, false));
        assertEquals(List.of("someone/Alpha", "someone/copy", "someone/old", "someone/zeta"),
                github.listOwnerRepos("someone", true, true));
    }

    @Test
    void anUnknownOwnerSaysSo() throws Exception {
        GitHubClient github = fakeGitHub();
        GitHubClient.GitHubException e = assertThrows(GitHubClient.GitHubException.class,
                () -> github.listOwnerRepos("nobody", false, false));
        assertEquals("No GitHub user or organization named \"nobody\"", e.getMessage());
    }
}
