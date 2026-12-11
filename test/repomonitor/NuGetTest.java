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

/** Finding a NuGet package's GitHub repo through a fake NuGet flat container. */
class NuGetTest {

    private HttpServer server;
    private final Map<String, String> answers = new HashMap<>();
    private final List<String> requested = new CopyOnWriteArrayList<>();
    private final List<String> agents = new CopyOnWriteArrayList<>();

    @AfterEach
    void stop() {
        if (server != null) server.stop(0);
    }

    private NuGet nuget() throws Exception {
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
        return new NuGet("http://127.0.0.1:" + server.getAddress().getPort());
    }

    private void versions(String id, String... vs) {
        answers.put("/" + id + "/index.json", "{\"versions\": [" + String.join(", ", java.util.Arrays.stream(vs).map(v -> "\"" + v + "\"").toList()) + "]}");
    }

    /** The nuspec of id at version v, with this metadata inside <metadata>. */
    private void nuspec(String id, String v, String metadata) {
        answers.put("/" + id + "/" + v + "/" + id + ".nuspec", "<?xml version=\"1.0\" encoding=\"utf-8\"?>"
                + "<package xmlns=\"http://schemas.microsoft.com/packaging/2013/05/nuspec.xsd\"><metadata><id>" + id + "</id>"
                + metadata + "</metadata></package>");
    }

    private static Dependencies.Resolution resolve(NuGet n, String id) {
        return n.resolve(new Dependencies.Dependency(id, "1.0", false));
    }

    @Test
    void repositoryUrl() throws Exception {
        NuGet n = nuget();
        versions("newtonsoft.json", "12.0.1", "13.0.3", "14.0.0-beta1");
        nuspec("newtonsoft.json", "13.0.3", "<repository type=\"git\" url=\"https://github.com/JamesNK/Newtonsoft.Json\" commit=\"abc\" />"
                + "<projectUrl>https://www.newtonsoft.com/json</projectUrl>");
        assertEquals("JamesNK/Newtonsoft.Json", (resolve(n, "Newtonsoft.Json")).repo());
        assertEquals(List.of("/newtonsoft.json/index.json", "/newtonsoft.json/13.0.3/newtonsoft.json.nuspec"), requested);
        assertEquals(List.of(CratesIo.USER_AGENT, CratesIo.USER_AGENT), agents);
    }

    @Test
    void onlyPrereleases() throws Exception {
        NuGet n = nuget();
        versions("p", "1.0.0-a", "1.0.0-b");
        nuspec("p", "1.0.0-b", "<repository url=\"https://github.com/o/p\" />");
        assertEquals("o/p", (resolve(n, "P")).repo());
        assertEquals("/p/1.0.0-b/p.nuspec", requested.get(1));
    }

    @Test
    void projectUrlFallback() throws Exception {
        NuGet n = nuget();
        versions("w", "1.0.0");
        nuspec("w", "1.0.0", "<projectUrl>https://github.com/o/r/wiki</projectUrl>");
        versions("x", "2.0.0");
        nuspec("x", "2.0.0", "<repository type=\"git\" /><projectUrl>https://github.com/o/x</projectUrl>");
        assertEquals("o/r", (resolve(n, "w")).repo());
        assertEquals("o/x", (resolve(n, "x")).repo());
    }

    @Test
    void notGitHub() throws Exception {
        NuGet n = nuget();
        versions("a", "1.0.0");
        nuspec("a", "1.0.0", "<repository type=\"git\" url=\"https://dev.azure.com/o/p/_git/r\" />");
        versions("b", "1.0.0");
        nuspec("b", "1.0.0", "");
        assertEquals("repository not on GitHub: dev.azure.com", resolve(n, "a").reason());
        assertEquals("no repository listed", resolve(n, "b").reason());
    }

    @Test
    void notFound() throws Exception {
        NuGet n = nuget();
        assertEquals("not found on NuGet", resolve(n, "No.Such").reason());
        requested.clear();
        assertEquals("not found on NuGet", resolve(n, "a/b").reason());
        assertEquals("not found on NuGet", resolve(n, "a b").reason());
        assertEquals(List.of(), requested);
    }

    @Test
    void errorsAreLookupErrors() throws Exception {
        NuGet n = nuget();
        answers.put("/down/index.json", "500");
        versions("junk", "1.0.0");
        answers.put("/junk/1.0.0/junk.nuspec", "not xml");
        for (Dependencies.Resolution r : List.of(resolve(n, "down"), resolve(n, "junk"),
                resolve(new NuGet("http://127.0.0.1:1"), "x"))) {
            assertTrue(r.reason().startsWith("NuGet error: "), r.reason());
            assertTrue(Dependencies.lookupFailed(new Dependencies.Unmapped(new Dependencies.Dependency("x", "", false), r.reason())));
        }
    }

    @Test
    void nuspecWithByteOrderMark() throws Exception {
        NuGet n = nuget();
        versions("bom", "1.0.0");
        answers.put("/bom/1.0.0/bom.nuspec", "\uFEFF<?xml version=\"1.0\"?><package><metadata><repository url=\"https://github.com/o/bom\" /></metadata></package>");
        assertEquals("o/bom", (resolve(n, "bom")).repo());
    }
    @Test
    void newestVersion() throws Exception {
        NuGet n = nuget();
        versions("serilog", "3.0.0", "4.2.0", "5.0.0-dev");
        nuspec("serilog", "4.2.0", "<repository type=\"git\" url=\"https://github.com/serilog/serilog\" />");
        assertEquals("4.2.0", resolve(n, "Serilog").latest());
    }
}
