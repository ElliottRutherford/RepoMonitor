package repomonitor;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static repomonitor.PythonFilesTest.names;
import static repomonitor.PythonFilesTest.unread;

class CargoFilesTest {

    @Test
    void readsAllDependencySections() {
        Dependencies.Parsed p = CargoFiles.parse("""
                [package]
                name = "me"
                version = "0.1.0"

                [dependencies]
                serde = "1"   # comment

                [dev-dependencies]
                tempfile = "3"

                [build-dependencies]
                cc = "1"

                [workspace.dependencies]
                anyhow = { version = "1" }

                [target.'cfg(target_os = "linux")'.dependencies]
                libc = "0.2"
                """);
        assertEquals("cargo", p.ecosystem());
        assertEquals(List.of("serde", "tempfile(dev)", "cc(dev)", "anyhow", "libc"), names(p));
        assertEquals("1", p.deps().get(0).spec());
    }

    @Test
    void tableForm() {
        Dependencies.Parsed p = CargoFiles.parse("""
                [dependencies.serde]
                version = "1"
                features = ["derive"]

                [package]
                name = "me"
                version = "0.1.0"
                """);
        assertEquals(List.of("serde"), names(p));
        assertEquals("1", p.deps().get(0).spec());
    }

    @Test
    void renamedCrate() {
        Dependencies.Parsed p = CargoFiles.parse("[dependencies]\njson = { package = \"serde_json\", version = \"1\" }\n");
        assertEquals(List.of("serde_json"), names(p));
    }

    @Test
    void gitPathRegistryWorkspace() {
        Dependencies.Parsed p = CargoFiles.parse("""
                [dependencies]
                a = { git = "https://github.com/o/a" }
                b = { git = "https://gitlab.com/o/b" }
                c = { path = "../c" }
                d = { version = "1", registry = "corp" }
                e = { workspace = true }
                """);
        assertEquals(List.of("a", "e"), names(p));
        assertEquals("https://github.com/o/a", p.deps().get(0).spec());
        assertEquals(List.of("b -> " + NpmRegistry.NON_REGISTRY, "c -> " + NpmRegistry.NON_REGISTRY,
                "d -> not on crates.io (registry corp)"), unread(p));
    }

    @Test
    void ignoresOtherTables() {
        Dependencies.Parsed p = CargoFiles.parse("""
                [package]
                name = "me"
                [features]
                default = ["x"]
                [patch.crates-io]
                foo = { path = "f" }
                """);
        assertEquals(List.of(), names(p));
        assertEquals(List.of(), unread(p));
    }

    @Test
    void multiLineInlineValue() {
        Dependencies.Parsed p = CargoFiles.parse("[dependencies]\ntokio = { version = \"1\", features = [\n  \"full\",\n] }\nrand = \"0.8\"\n");
        assertEquals(List.of("tokio", "rand"), names(p));
    }

    @Test
    void dottedKeys() {
        Dependencies.Parsed p = CargoFiles.parse("""
                [dependencies]
                tokio.workspace = true
                serde.version = "1"
                serde.features = ["derive"]
                mylib.path = "../mylib"
                rand = "0.8"
                """);
        assertEquals(List.of("tokio", "serde", "rand"), names(p));
        assertEquals("1", p.deps().get(1).spec());
        assertEquals(List.of("mylib -> " + NpmRegistry.NON_REGISTRY), unread(p));
    }

    @Test
    void registryIndexIsNotCratesIo() {
        Dependencies.Parsed p = CargoFiles.parse("[dependencies]\nfoo = { version = \"1\", registry-index = \"https://corp/index\" }\n");
        assertEquals(List.of(), names(p));
        assertEquals(List.of("foo -> not on crates.io (registry https://corp/index)"), unread(p));
    }
}
