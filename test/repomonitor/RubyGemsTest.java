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

/** Finding a gem's GitHub repo through a fake RubyGems. */
class RubyGemsTest {

    private HttpServer server;
    private final Map<String, String> answers = new HashMap<>();
    private final List<String> requested = new CopyOnWriteArrayList<>();
    private final List<String> agents = new CopyOnWriteArrayList<>();
    private final List<Long> arrivals = new CopyOnWriteArrayList<>();

    @AfterEach
    void stop() {
        if (server != null) server.stop(0);
    }

    private RubyGems gems(Duration gap) throws Exception {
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
        return new RubyGems("http://127.0.0.1:" + server.getAddress().getPort(), gap);
    }

    private RubyGems gems() throws Exception {
        return gems(Duration.ZERO);
    }

    /** A gem whose answer is the given JSON object members, e.g. "\"source_code_uri\": \"https://…\"". */
    private void gem(String name, String members) {
        answers.put("/api/v1/gems/" + name + ".json", "{\"name\": \"" + name + "\"" + (members.isEmpty() ? "" : ", " + members) + "}");
    }

    private static String q(String s) {
        return s == null ? "null" : "\"" + s + "\"";
    }

    private static Dependencies.Resolution resolve(RubyGems c, String name) {
        return c.resolve(new Dependencies.Dependency(name, "1", false));
    }

    @Test
    void sourceCodeUri() throws Exception {
        RubyGems c = gems();
        gem("rails", "\"source_code_uri\": \"https://github.com/rails/rails/tree/v8.1.4.1\", \"homepage_uri\": \"https://rubyonrails.org\"");
        assertEquals(Dependencies.Resolution.repo("rails/rails"), resolve(c, "rails"));
        assertEquals(List.of(CratesIo.USER_AGENT), agents);
    }

    @Test
    void blobPath() throws Exception {
        RubyGems c = gems();
        gem("rspec-core", "\"source_code_uri\": \"https://github.com/rspec/rspec/blob/rspec-core-v3.13.7/rspec-core\"");
        assertEquals(Dependencies.Resolution.repo("rspec/rspec"), resolve(c, "rspec-core"));
    }

    @Test
    void homepageThenMetadataThenBugTracker() throws Exception {
        RubyGems c = gems();
        gem("h", "\"source_code_uri\": null, \"homepage_uri\": \"https://github.com/o/h\"");
        gem("m", "\"homepage_uri\": \"https://m.dev\", \"metadata\": {\"source_code_uri\": \"https://github.com/o/m\"}");
        gem("b", "\"homepage_uri\": \"https://b.dev\", \"bug_tracker_uri\": \"https://github.com/o/b/issues\"");
        assertEquals(Dependencies.Resolution.repo("o/h"), resolve(c, "h"));
        assertEquals(Dependencies.Resolution.repo("o/m"), resolve(c, "m"));
        assertEquals(Dependencies.Resolution.repo("o/b"), resolve(c, "b"));
    }

    @Test
    void notGitHub() throws Exception {
        RubyGems c = gems();
        gem("g", "\"source_code_uri\": \"https://gitlab.com/o/r\"");
        gem("n", "");
        assertEquals("repository not on GitHub: gitlab.com", resolve(c, "g").reason());
        assertEquals("no repository listed", resolve(c, "n").reason());
    }

    @Test
    void notFound() throws Exception {
        assertEquals("not found on RubyGems", resolve(gems(), "nope").reason());
    }

    @Test
    void errorsAreLookupErrors() throws Exception {
        RubyGems c = gems();
        answers.put("/api/v1/gems/down.json", "500");
        for (Dependencies.Resolution r : List.of(resolve(c, "down"),
                resolve(new RubyGems("http://127.0.0.1:1", Duration.ZERO), "x"))) {
            assertTrue(r.reason().startsWith("RubyGems error: "), r.reason());
            assertTrue(Dependencies.lookupFailed(new Dependencies.Unmapped(new Dependencies.Dependency("x", "", false), r.reason())));
        }
    }

    @Test
    void githubGemNeedsNoRequest() throws Exception {
        RubyGems c = gems();
        assertEquals(Dependencies.Resolution.repo("o/a"),
                c.resolve(new Dependencies.Dependency("a", "https://github.com/o/a", false)));
        assertEquals(List.of(), requested);
    }

    @Test
    void paced() throws Exception {
        RubyGems c = gems(Duration.ofMillis(200));
        for (String n : List.of("a", "b", "c", "d")) gem(n, "\"source_code_uri\": \"https://github.com/o/" + n + "\"");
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
    void newestVersion() throws Exception {
        RubyGems c = gems();
        gem("rails", "\"version\": \"8.0.1\", \"source_code_uri\": \"https://github.com/rails/rails\"");
        assertEquals("8.0.1", resolve(c, "rails").latest());
    }
}
