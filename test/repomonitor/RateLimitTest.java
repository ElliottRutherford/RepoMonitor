package repomonitor;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Waiting and retrying when GitHub asks the client to slow down. */
class RateLimitTest {

    static final long NOW = 1_800_000_000L;

    // ---------- the decision ----------

    @Test
    void retryAfterIsObeyed() {
        assertEquals(7, GitHubClient.retryDelaySeconds(429, "", "7", "4000", null, 0, NOW));
        assertEquals(30, GitHubClient.retryDelaySeconds(403, "You have exceeded a secondary rate limit", "30", null, null, 1, NOW));
    }

    @Test
    void withoutRetryAfterWaitAMinuteThenLonger() {
        assertEquals(60, GitHubClient.retryDelaySeconds(429, "", null, "4000", null, 0, NOW));
        assertEquals(120, GitHubClient.retryDelaySeconds(429, "", null, "4000", null, 1, NOW));
    }

    @Test
    void hourlyLimitWaitsForTheResetOnlyIfItIsSoon() {
        assertEquals(46, GitHubClient.retryDelaySeconds(403, "API rate limit exceeded", null, "0", Long.toString(NOW + 45), 0, NOW));
        assertEquals(-1, GitHubClient.retryDelaySeconds(403, "API rate limit exceeded", null, "0", Long.toString(NOW + 3000), 0, NOW));
    }

    @Test
    void givesUp() {
        assertEquals(-1, GitHubClient.retryDelaySeconds(429, "", "5", null, null, GitHubClient.MAX_RETRIES, NOW), "too many tries");
        assertEquals(-1, GitHubClient.retryDelaySeconds(429, "", "600", null, null, 0, NOW), "too long a wait");
        assertEquals(-1, GitHubClient.retryDelaySeconds(403, "Resource not accessible", null, "4000", null, 0, NOW), "403 that is not a limit");
        assertEquals(-1, GitHubClient.retryDelaySeconds(404, "Not Found", null, null, null, 0, NOW));
        assertEquals(-1, GitHubClient.retryDelaySeconds(500, "", "1", null, null, 0, NOW));
    }

    // ---------- the loop, against a fake GitHub ----------

    private HttpServer server;

    /** A fake GitHub that answers 429 (retry after 1 s) to the first `refusals` requests for the repo itself. */
    private GitHubClient fakeGitHub(int refusals, AtomicInteger repoRequests) throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            int status = 200;
            String body = "[]";
            if (path.equals("/repos/o/r")) {
                if (repoRequests.incrementAndGet() <= refusals) {
                    exchange.getResponseHeaders().add("retry-after", "1");
                    status = 429;
                    body = "{\"message\": \"You have exceeded a secondary rate limit.\"}";
                } else {
                    body = "{\"full_name\": \"o/r\", \"default_branch\": \"main\", \"description\": \"\","
                            + " \"created_at\": \"2015-01-01T00:00:00Z\", \"pushed_at\": \"2016-01-01T00:00:00Z\"}";
                }
            } else if (path.endsWith("/releases/latest")) {
                status = 404;
                body = "{\"message\": \"Not Found\"}";
            }
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        return new GitHubClient("", "http://127.0.0.1:" + server.getAddress().getPort());
    }

    @AfterEach
    void stop() {
        if (server != null) server.stop(0);
    }

    @Test
    void aRefusedRequestSucceedsAfterWaiting() throws Exception {
        AtomicInteger requests = new AtomicInteger();
        GitHubClient github = fakeGitHub(1, requests);
        List<String> notices = new CopyOnWriteArrayList<>();
        github.onNotice(notices::add);
        long start = System.nanoTime();
        RepoHealth h = github.fetch("o/r", 6);
        long tookMs = (System.nanoTime() - start) / 1_000_000;
        assertEquals("o/r", h.fullName());
        assertEquals(2, requests.get());
        assertTrue(tookMs >= 900, "waited about a second, took " + tookMs + " ms");
        assertEquals(List.of("GitHub asked to slow down; waiting 1 s before continuing..."), notices);
    }

    @Test
    void givesUpAfterTheRetriesWithAClearMessage() throws Exception {
        AtomicInteger requests = new AtomicInteger();
        GitHubClient github = fakeGitHub(99, requests);
        GitHubClient.GitHubException e = assertThrows(GitHubClient.GitHubException.class, () -> github.fetch("o/r", 6));
        assertEquals(429, e.status);
        assertEquals(1 + GitHubClient.MAX_RETRIES, requests.get());
        assertTrue(e.getMessage().contains("kept asking to slow down"), e.getMessage());
    }
}
