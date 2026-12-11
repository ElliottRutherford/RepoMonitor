package repomonitor;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Finding a crate's GitHub repo through a fake crates.io. */
class CratesIoTest {

    private HttpServer server;
    private final Map<String, String> answers = new HashMap<>();
    private final List<String> requested = new CopyOnWriteArrayList<>();
    private final List<String> agents = new CopyOnWriteArrayList<>();
    private final List<Long> arrivals = new CopyOnWriteArrayList<>();

    @AfterEach
    void stop() {
        if (server != null) server.stop(0);
    }

    private CratesIo crates(Duration gap) throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Executors.newCachedThreadPool());
        server.createContext("/", exchange -> {
            arrivals.add(System.nanoTime());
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
        return new CratesIo("http://127.0.0.1:" + server.getAddress().getPort(), gap);
    }

    private CratesIo crates() throws Exception {
        return crates(Duration.ZERO);
    }

    private void crate(String name, String repository, String homepage) {
        answers.put("/api/v1/crates/" + name, "{\"crate\": {\"name\": \"" + name + "\", \"repository\": " + q(repository)
                + ", \"homepage\": " + q(homepage) + "}}");
    }

    private static String q(String s) {
        return s == null ? "null" : "\"" + s + "\"";
    }

    private static Dependencies.Resolution resolve(CratesIo c, String name) {
        return c.resolve(new Dependencies.Dependency(name, "1", false));
    }

    @Test
    void repositoryField() throws Exception {
        CratesIo c = crates();
        crate("serde", "https://github.com/serde-rs/serde", "https://serde.rs");
        assertEquals(Dependencies.Resolution.repo("serde-rs/serde"), resolve(c, "serde"));
        assertEquals(List.of("repo-health-monitor (https://github.com/ElliottRutherford/RepoMonitor)"), agents);
    }

    @Test
    void monorepoPath() throws Exception {
        CratesIo c = crates();
        crate("sub", "https://github.com/o/r/tree/main/sub", null);
        assertEquals(Dependencies.Resolution.repo("o/r"), resolve(c, "sub"));
    }

    @Test
    void homepageWhenRepositoryIsNotGitHub() throws Exception {
        CratesIo c = crates();
        crate("h", null, "https://github.com/o/h");
        assertEquals(Dependencies.Resolution.repo("o/h"), resolve(c, "h"));
    }

    @Test
    void notGitHub() throws Exception {
        CratesIo c = crates();
        crate("g", "https://gitlab.com/o/r", null);
        crate("n", null, null);
        assertEquals("repository not on GitHub: gitlab.com", resolve(c, "g").reason());
        assertEquals("no repository listed", resolve(c, "n").reason());
    }

    @Test
    void notFound() throws Exception {
        assertEquals("not found on crates.io", resolve(crates(), "nope").reason());
    }

    @Test
    void errorsAreLookupErrors() throws Exception {
        CratesIo c = crates();
        answers.put("/api/v1/crates/down", "500");
        for (Dependencies.Resolution r : List.of(resolve(c, "down"),
                resolve(new CratesIo("http://127.0.0.1:1", Duration.ZERO), "x"))) {
            assertTrue(r.reason().startsWith("crates.io error: "), r.reason());
            assertTrue(Dependencies.lookupFailed(new Dependencies.Unmapped(new Dependencies.Dependency("x", "", false), r.reason())));
        }
    }

    @Test
    void gitDependencyNeedsNoRequest() throws Exception {
        CratesIo c = crates();
        assertEquals(Dependencies.Resolution.repo("o/a"),
                c.resolve(new Dependencies.Dependency("a", "https://github.com/o/a", false)));
        assertEquals(List.of(), requested);
    }

    @Test
    void pacedAcrossThreads() throws Exception {
        CratesIo c = crates(Duration.ofMillis(200));
        for (String n : List.of("a", "b", "c", "d")) crate(n, "https://github.com/o/" + n, null);
        ExecutorService pool = Executors.newFixedThreadPool(4);
        List<Future<Dependencies.Resolution>> all = pool.invokeAll(List.of(
                () -> resolve(c, "a"), () -> resolve(c, "b"), () -> resolve(c, "c"), () -> resolve(c, "d")));
        for (Future<Dependencies.Resolution> f : all) assertTrue(f.get().repo() != null);
        pool.shutdown();
        List<Long> sorted = arrivals.stream().sorted().toList();
        for (int i = 1; i < sorted.size(); i++) {
            long gapMs = (sorted.get(i) - sorted.get(i - 1)) / 1_000_000;
            assertTrue(gapMs >= 100, "requests " + gapMs + " ms apart");   // arrival jitters; unpaced is ~0 ms. PacerTest checks the exact spacing
        }
    }

    @Test
    void gitHubLinkThatIsNotARepo() {
        assertEquals("GitHub link isn't a repo: https://github.com/rust-lang", NpmRegistry.notOnGitHub("https://github.com/rust-lang"));
        assertEquals("repository not on GitHub: gitlab.com", NpmRegistry.notOnGitHub("https://gitlab.com/o/r"));
    }

    @Test
    void notOnGitHubDropsControlCharacters() {
        assertEquals("GitHub link isn't a repo: https://github.com/o[2J", NpmRegistry.notOnGitHub("https://github.com/o\u001b[2J"));
    }
    @Test
    void newestVersion() throws Exception {
        CratesIo c = crates();
        answers.put("/api/v1/crates/serde", "{\"crate\": {\"name\": \"serde\", \"max_version\": \"2.0.0-rc.1\", \"max_stable_version\": \"1.0.217\", \"repository\": \"https://github.com/serde-rs/serde\"}}");
        answers.put("/api/v1/crates/pre", "{\"crate\": {\"name\": \"pre\", \"max_version\": \"0.1.0-alpha\", \"max_stable_version\": null, \"repository\": \"https://github.com/o/pre\"}}");
        assertEquals("1.0.217", resolve(c, "serde").latest());
        assertEquals("0.1.0-alpha", resolve(c, "pre").latest());
    }
}
