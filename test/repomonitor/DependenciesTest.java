package repomonitor;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** Picking a reader by file name, and the shared lookup loop. */
class DependenciesTest {

    static Dependencies.Dependency dep(String name, String spec, boolean dev) {
        return new Dependencies.Dependency(name, spec, dev);
    }

    @Test
    void unsupportedFileName(@TempDir Path dir) throws Exception {
        Path f = dir.resolve("setup.py");
        Files.writeString(f, "x");
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> Dependencies.read(f));
        assertEquals("Not a supported build file (use package.json, pom.xml, build.gradle(.kts) or libs.versions.toml)",
                e.getMessage());
    }

    @Test
    void unreadComeFirst() throws Exception {
        Dependencies.Unmapped x = new Dependencies.Unmapped(dep("x", "", false), "r");
        Dependencies.Mapping m = Dependencies.map(List.of(dep("a", "1", false)), List.of(x),
                d -> Dependencies.Resolution.none("q"));
        assertEquals(List.of(x, new Dependencies.Unmapped(dep("a", "1", false), "q")), m.unmapped());
        assertEquals(2, m.packageCount());
    }

    @Test
    void anUnexpectedExceptionOnlyAffectsItsDependency() throws Exception {
        Dependencies.Mapping m = Dependencies.map(List.of(dep("boom", "1", false), dep("ok", "1", false)), List.of(),
                d -> {
                    if (d.name().equals("boom")) throw new IllegalStateException("kaput");
                    return Dependencies.Resolution.repo("o/ok");
                });
        assertEquals(List.of("o/ok"), List.copyOf(m.repos().keySet()));
        assertEquals("lookup error: kaput", m.unmapped().get(0).reason());
    }

    @Test
    void readExplainsFilesThatAreNotUtf8(@TempDir Path dir) throws Exception {
        Path utf16 = dir.resolve("package.json");
        Files.writeString(utf16, "{\"dependencies\":{\"a\":\"1\"}}", StandardCharsets.UTF_16);
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> Dependencies.read(utf16));
        assertEquals("Not a valid package.json: it isn't UTF-8 text (save it as UTF-8)", e.getMessage());

        Path ok = dir.resolve("sub").resolve("package.json");
        Files.createDirectories(ok.getParent());
        Files.writeString(ok, "{\"dependencies\":{\"a\":\"1\"}}");
        assertEquals(new Dependencies.Parsed("npm", List.of(dep("a", "1", false)), List.of()), Dependencies.read(ok));
    }
}
