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
import static org.junit.jupiter.api.Assertions.assertTimeout;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Reading go.mod and finding each module's GitHub repo. */
class GoModulesTest {

    private HttpServer server;
    private final Map<String, String> pages = new HashMap<>();   // request path -> page, or "500"
    private final List<String> requested = new CopyOnWriteArrayList<>();

    @AfterEach
    void stop() {
        if (server != null) server.stop(0);
    }

    /** A GoModules whose "domains" are pages on a local server, keyed by "/<module path>". */
    private GoModules go() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            requested.add(path);
            String body = pages.get(path);
            if ("slow".equals(body)) {   // headers at once, then a body that never finishes
                exchange.sendResponseHeaders(200, 0);
                exchange.getResponseBody().write("<html>".getBytes(StandardCharsets.UTF_8));
                exchange.getResponseBody().flush();
                try { Thread.sleep(30_000); } catch (InterruptedException e) { /* server stopping */ }
                exchange.close();
                return;
            }
            if ("drop".equals(body)) {   // the connection closes with no answer: an I/O error for the client
                exchange.close();
                return;
            }
            if (body != null && body.startsWith("delay:")) {   // a slow page: a second lookup arrives meanwhile
                body = body.substring(6);
                try { Thread.sleep(300); } catch (InterruptedException e) { /* server stopping */ }
            }
            int status = body == null ? 404 : body.equals("500") ? 500 : body.startsWith("404:") ? 404 : 200;
            if (status == 404 && body != null) body = body.substring(4);
            byte[] bytes = (status != 500 && body != null ? body : "").getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
            if (bytes.length > 0) exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        return new GoModules("http://127.0.0.1:" + server.getAddress().getPort() + "/");
    }

    private static String imp(String prefix, String url) {
        return "<meta name=\"go-import\" content=\"" + prefix + " git " + url + "\">";
    }

    private static Dependencies.Resolution resolve(GoModules g, String path) {
        return g.resolve(new Dependencies.Dependency(path, "v1.0.0", false));
    }

    private static List<String> names(Dependencies.Parsed p) {
        return p.deps().stream().map(Dependencies.Dependency::name).toList();
    }

    @Test
    void readsRequireLinesAndBlocks() {
        Dependencies.Parsed p = GoModules.parse("""
                module example.com/app

                go 1.22
                toolchain go1.22.3

                require github.com/spf13/cobra v1.8.0 // the CLI

                require (
                \tgolang.org/x/net v0.25.0
                \tgithub.com/pkg/errors v0.9.1 // indirect
                \t// a comment line
                \tgo.uber.org/zap v1.27.0
                )
                exclude golang.org/x/net v0.1.0
                retract v1.0.0
                """);
        assertEquals("go", p.ecosystem());
        assertEquals(List.of("github.com/spf13/cobra", "golang.org/x/net", "go.uber.org/zap"), names(p));
        assertEquals("v1.8.0", p.deps().get(0).spec());
        assertEquals(List.of(), p.unread());
    }

    @Test
    void replaceDirectives() {
        Dependencies.Parsed p = GoModules.parse("""
                module m
                require (
                    github.com/a/old v1.0.0
                    github.com/b/lib v1.2.0
                    github.com/c/local v0.1.0
                )
                replace github.com/a/old => github.com/a/new v1.1.0
                replace (
                    github.com/b/lib v1.2.0 => gitlab.com/b/fork v1.3.0
                    github.com/c/local => ../local
                )
                """);
        assertEquals(List.of("github.com/a/new", "gitlab.com/b/fork"), names(p));
        assertEquals("v1.3.0", p.deps().get(1).spec());
        assertEquals(List.of("github.com/c/local: replaced by a local folder"),
                p.unread().stream().map(u -> u.dependency().name() + ": " + u.reason()).toList());
    }

    @Test
    void gitHubPathsNeedNoNetwork() throws Exception {
        GoModules g = go();
        assertEquals(Dependencies.Resolution.repo("spf13/cobra"), resolve(g, "github.com/spf13/cobra/v2"));
        assertEquals(Dependencies.Resolution.repo("aws/aws-sdk-go-v2"), resolve(g, "github.com/aws/aws-sdk-go-v2/service/s3"));
        assertEquals(List.of(), requested);
    }

    @Test
    void goImportNamesGitHub() throws Exception {
        GoModules g = go();
        pages.put("/google.golang.org/grpc", "<html><head>" + imp("google.golang.org/grpc", "https://github.com/grpc/grpc-go")
                + "</head></html>");
        assertEquals(Dependencies.Resolution.repo("grpc/grpc-go"), resolve(g, "google.golang.org/grpc"));
    }

    @Test
    void multiLineTagContentFirst() throws Exception {
        GoModules g = go();
        pages.put("/k8s.io/client-go", "<html><head>\n  <meta\n    content=\"k8s.io/client-go\n       git https://github.com/kubernetes/client-go\"\n"
                + "    name=\"go-import\">\n</head></html>");
        assertEquals(Dependencies.Resolution.repo("kubernetes/client-go"), resolve(g, "k8s.io/client-go"));
    }

    @Test
    void goSourceWhenImportIsNotGitHub() throws Exception {
        GoModules g = go();
        pages.put("/gopkg.in/yaml.v3", imp("gopkg.in/yaml.v3", "https://gopkg.in/yaml.v3")
                + "<meta name=\"go-source\" content=\"gopkg.in/yaml.v3 _ https://github.com/go-yaml/yaml/tree/v3.0.1{/dir} "
                + "https://github.com/go-yaml/yaml/blob/v3.0.1{/dir}/{file}#L{line}\">");
        assertEquals(Dependencies.Resolution.repo("go-yaml/yaml"), resolve(g, "gopkg.in/yaml.v3"));
    }

    @Test
    void googlesourceMirror() throws Exception {
        GoModules g = go();
        pages.put("/golang.org/x/net", imp("golang.org/x/net", "https://go.googlesource.com/net"));
        assertEquals(Dependencies.Resolution.repo("golang/net"), resolve(g, "golang.org/x/net"));
    }

    @Test
    void longestPrefixWins() throws Exception {
        GoModules g = go();
        pages.put("/cloud.google.com/go/storage", imp("cloud.google.com/go", "https://github.com/googleapis/google-cloud-go")
                + imp("cloud.google.com/go/storage", "https://github.com/x/storage"));
        pages.put("/cloud.google.com/go/pubsub", imp("cloud.google.com/go", "https://github.com/googleapis/google-cloud-go"));
        assertEquals(Dependencies.Resolution.repo("x/storage"), resolve(g, "cloud.google.com/go/storage"));
        assertEquals(Dependencies.Resolution.repo("googleapis/google-cloud-go"), resolve(g, "cloud.google.com/go/pubsub"));
    }

    @Test
    void samePrefixLookedUpOnce() throws Exception {
        GoModules g = go();
        pages.put("/go.opentelemetry.io/otel", imp("go.opentelemetry.io/otel", "https://github.com/open-telemetry/opentelemetry-go"));
        assertEquals(Dependencies.Resolution.repo("open-telemetry/opentelemetry-go"), resolve(g, "go.opentelemetry.io/otel"));
        assertEquals(Dependencies.Resolution.repo("open-telemetry/opentelemetry-go"), resolve(g, "go.opentelemetry.io/otel/sdk"));
        assertEquals(List.of("/go.opentelemetry.io/otel"), requested);
    }

    @Test
    void notGitHubAndNoTag() throws Exception {
        GoModules g = go();
        pages.put("/example.org/lib", imp("example.org/lib", "https://gitlab.com/a/b"));
        pages.put("/example.com/none", "<html><head><title>hi</title></head></html>");
        assertEquals(Dependencies.Resolution.none("repository not on GitHub: gitlab.com"), resolve(g, "example.org/lib"));
        assertEquals(Dependencies.Resolution.none("no go-import tag at example.com"), resolve(g, "example.com/none"));
    }

    @Test
    void errorsAreLookupErrors() throws Exception {
        GoModules g = go();
        pages.put("/example.com/broken", "500");
        Dependencies.Resolution broken = resolve(g, "example.com/broken");
        Dependencies.Resolution unreachable = resolve(new GoModules("http://127.0.0.1:1/"), "example.com/x");
        for (Dependencies.Resolution r : List.of(broken, unreachable)) {
            assertTrue(r.reason().startsWith("Go lookup error: "), r.reason());
            assertTrue(Dependencies.lookupFailed(new Dependencies.Unmapped(
                    new Dependencies.Dependency("x", "", false), r.reason())));
        }
    }

    @Test
    void answerIsCapped() throws Exception {
        GoModules g = go();
        pages.put("/example.com/huge", "x".repeat(3_000_000) + imp("example.com/huge", "https://github.com/a/huge"));
        assertTimeout(java.time.Duration.ofSeconds(10), () ->
                assertEquals(Dependencies.Resolution.none("no go-import tag at example.com"), resolve(g, "example.com/huge")));
    }

    @Test
    void longestCachedPrefixWins() throws Exception {
        GoModules g = go();
        pages.put("/cloud.google.com/go/storage", imp("cloud.google.com/go", "https://github.com/googleapis/google-cloud-go")
                + imp("cloud.google.com/go/storage", "https://github.com/x/storage"));
        pages.put("/cloud.google.com/go/pubsub", imp("cloud.google.com/go", "https://github.com/googleapis/google-cloud-go"));
        resolve(g, "cloud.google.com/go/storage");
        resolve(g, "cloud.google.com/go/pubsub");   // both prefixes are cached now
        for (int i = 0; i < 5; i++) {
            assertEquals(Dependencies.Resolution.repo("x/storage"), resolve(g, "cloud.google.com/go/storage/sub" + i));
        }
        assertEquals(2, requested.size());
    }

    @Test
    void tagsOnANotFoundPageStillCount() throws Exception {
        GoModules g = go();
        pages.put("/example.com/vanity", "404:" + imp("example.com/vanity", "https://github.com/a/vanity"));
        pages.put("/example.com/gone", "404:<html>not found</html>");
        assertEquals(Dependencies.Resolution.repo("a/vanity"), resolve(g, "example.com/vanity"));
        assertTrue(resolve(g, "example.com/gone").reason().startsWith("Go lookup error: HTTP 404"));
    }

    @Test
    void requireBlockWithoutSpace() {
        Dependencies.Parsed p = GoModules.parse("module m\nrequire(\n\tgolang.org/x/net v0.25.0\n)\n");
        assertEquals(List.of("golang.org/x/net"), names(p));
    }

    @Test
    void windowsReplaceFolder() {
        Dependencies.Parsed p = GoModules.parse("module m\nrequire (\n a/b v1.0.0\n c/d v1.0.0\n)\n"
                + "replace a/b => C:\\src\\b\nreplace c/d => D:/src/d\n");
        assertEquals(List.of(), names(p));
        assertEquals(2, p.unread().size());
    }

    @Test
    void slowPageGivesUp() throws Exception {
        GoModules g = go();
        g.readTimeout = java.time.Duration.ofSeconds(1);
        pages.put("/example.com/slow", "slow");
        assertTimeout(java.time.Duration.ofSeconds(8), () ->
                assertTrue(resolve(g, "example.com/slow").reason().startsWith("Go lookup error: "), "lookup error"));
    }

    @Test
    void gitTagWinsOverModTagForTheSamePrefix() throws Exception {
        GoModules g = go();
        pages.put("/ex.org/m", "<meta name=\"go-import\" content=\"ex.org/m mod https://proxy.ex.org\">" + imp("ex.org/m", "https://github.com/o/m"));
        assertEquals(Dependencies.Resolution.repo("o/m"), resolve(g, "ex.org/m"));
    }

    @Test
    void unquotedAttributes() throws Exception {
        GoModules g = go();
        pages.put("/ex.org/u", "<meta name=go-import content=\"ex.org/u git https://github.com/o/u\">");
        assertEquals(Dependencies.Resolution.repo("o/u"), resolve(g, "ex.org/u"));
    }

    @Test
    void siblingsLookedUpTogetherFetchOnce() throws Exception {
        GoModules g = go();
        pages.put("/ex.org/a", "delay:" + imp("ex.org", "https://github.com/o/x"));
        pages.put("/ex.org/b", "delay:" + imp("ex.org", "https://github.com/o/x"));
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(2);
        var a = pool.submit(() -> resolve(g, "ex.org/a"));
        var b = pool.submit(() -> resolve(g, "ex.org/b"));
        assertEquals(Dependencies.Resolution.repo("o/x"), a.get());
        assertEquals(Dependencies.Resolution.repo("o/x"), b.get());
        pool.shutdown();
        assertEquals(1, requested.size(), requested.toString());
    }

    @Test
    void anUnreachableHostFailsOnce() throws Exception {
        GoModules g = go();
        pages.put("/ex.org/net", "drop");
        pages.put("/ex.org/sys", "drop");
        Dependencies.Resolution first = resolve(g, "ex.org/net");
        assertTrue(first.reason().startsWith("Go lookup error: "), first.reason());
        int requests = requested.size();
        Dependencies.Resolution second = resolve(g, "ex.org/sys");
        assertTrue(second.reason().startsWith("Go lookup error: "), second.reason());
        assertEquals(requests, requested.size(), "the second module on a failed host made a request");
    }

    @Test
    void gitHubOrgLinkInTags() throws Exception {
        GoModules g = go();
        pages.put("/ex.org/g", imp("ex.org/g", "https://github.com/org"));
        assertEquals("GitHub link isn't a repo: https://github.com/org", resolve(g, "ex.org/g").reason());
    }
}
