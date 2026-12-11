package repomonitor;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LockFilesTest {

    static Dependencies.Dependency dep(String name, String spec, boolean dev) {
        return new Dependencies.Dependency(name, spec, dev);
    }

    static LockFiles.Locked locked(String name, String version, List<String> via, boolean dev) {
        return new LockFiles.Locked(name, version, via, dev);
    }

    static final String EXPRESS = """
            {"name": "app", "lockfileVersion": 3, "packages": {
              "": {"dependencies": {"express": "^4.18.0"}},
              "node_modules/express": {"version": "4.18.2", "resolved": "https://registry.npmjs.org/express/-/express-4.18.2.tgz",
                                       "dependencies": {"qs": "6.11.0"}},
              "node_modules/qs": {"version": "6.11.0", "resolved": "https://registry.npmjs.org/qs/-/qs-6.11.0.tgz"}
            }}""";

    @Test
    void npmDirectAndTransitive() {
        LockFiles.Lock lock = LockFiles.npm(EXPRESS, List.of(dep("express", "^4.18.0", false)));
        assertEquals("package-lock.json", lock.file());
        assertEquals(Map.of("express", "4.18.2"), lock.direct());
        assertEquals(List.of(locked("qs", "6.11.0", List.of("express"), false)), lock.transitive());
        assertNull(lock.note());
    }

    @Test
    void npmNestedCopyIsTransitive() {
        String text = """
                {"lockfileVersion": 3, "packages": {"": {},
                  "node_modules/lodash": {"version": "4.17.21"},
                  "node_modules/a": {"version": "1.0.0", "dependencies": {"lodash": "4.17.15"}},
                  "node_modules/a/node_modules/lodash": {"version": "4.17.15"}}}""";
        LockFiles.Lock lock = LockFiles.npm(text, List.of(dep("lodash", "^4.17.0", false), dep("a", "^1.0.0", false)));
        assertEquals(Map.of("lodash", "4.17.21", "a", "1.0.0"), lock.direct());
        assertEquals(List.of(locked("lodash", "4.17.15", List.of("a"), false)), lock.transitive());
    }

    @Test
    void npmNodeLookupResolution() {
        String text = """
                {"lockfileVersion": 3, "packages": {"": {},
                  "node_modules/a": {"version": "1.0.0", "dependencies": {"b": "^2"}},
                  "node_modules/a/node_modules/b": {"version": "2.0.0"},
                  "node_modules/b": {"version": "1.0.0"},
                  "node_modules/c": {"version": "1.0.0", "dependencies": {"b": "^1"}}}}""";
        LockFiles.Lock lock = LockFiles.npm(text, List.of(dep("a", "1", false)));
        assertEquals(List.of(locked("b", "2.0.0", List.of("a"), false)), lock.transitive());
    }

    @Test
    void npmDevOnly() {
        String text = """
                {"lockfileVersion": 3, "packages": {"": {},
                  "node_modules/jest": {"version": "29.0.0", "dependencies": {"x": "1", "shared": "1"}},
                  "node_modules/app": {"version": "1.0.0", "dependencies": {"shared": "1"}},
                  "node_modules/x": {"version": "1.0.0"},
                  "node_modules/shared": {"version": "1.0.0"}}}""";
        LockFiles.Lock lock = LockFiles.npm(text, List.of(dep("app", "1", false), dep("jest", "29", true)));
        assertEquals(List.of(locked("shared", "1.0.0", List.of("app", "jest"), false), locked("x", "1.0.0", List.of("jest"), true)),
                lock.transitive().stream().sorted(java.util.Comparator.comparing(LockFiles.Locked::name)).toList());
    }

    @Test
    void npmSkipsLinksAndUnreachable() {
        String text = """
                {"lockfileVersion": 3, "packages": {"": {},
                  "node_modules/a": {"version": "1.0.0", "dependencies": {"mine": "*", "g": "*"}},
                  "node_modules/mine": {"resolved": "packages/mine", "link": true},
                  "packages/mine": {"version": "0.1.0", "dependencies": {"deep": "1"}},
                  "node_modules/deep": {"version": "1.0.0"},
                  "node_modules/g": {"version": "1.0.0", "resolved": "git+ssh://git@github.com/o/g.git#abc"},
                  "node_modules/leftover": {"version": "1.0.0"}}}""";
        LockFiles.Lock lock = LockFiles.npm(text, List.of(dep("a", "1", false)));
        assertEquals(List.of(), lock.transitive());
    }

    @Test
    void npmCycleEnds() {
        String text = """
                {"lockfileVersion": 3, "packages": {"": {},
                  "node_modules/a": {"version": "1.0.0", "dependencies": {"b": "1"}},
                  "node_modules/b": {"version": "1.0.0", "peerDependencies": {"a": "1"}, "dependencies": {"c": "1"}},
                  "node_modules/c": {"version": "1.0.0", "dependencies": {"b": "1"}}}}""";
        LockFiles.Lock lock = LockFiles.npm(text, List.of(dep("a", "1", false)));
        assertEquals(List.of("b", "c"), lock.transitive().stream().map(LockFiles.Locked::name).toList());
    }

    @Test
    void npmLockfileV1Note() {
        LockFiles.Lock lock = LockFiles.npm("{\"lockfileVersion\": 1, \"dependencies\": {}}", List.of());
        assertEquals("package-lock.json is lockfileVersion 1, which isn't read; npm 7 or later writes a newer one", lock.note());
        assertEquals(Map.of(), lock.direct());
    }

    @Test
    void npmGarbledNote() {
        LockFiles.Lock lock = LockFiles.npm("{\"lockfileVersion\": 3, \"packages\": {", List.of());
        assertTrue(lock.note().startsWith("package-lock.json couldn't be read ("), lock.note());
        assertTrue(lock.note().endsWith("); versions from package.json"), lock.note());
        assertTrue(!lock.note().contains("error: "));
    }

    @Test
    void readAttachesLock(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("package.json"), "{\"dependencies\": {\"express\": \"^4.18.0\"}}");
        Files.writeString(dir.resolve("package-lock.json"), EXPRESS);
        assertEquals(Map.of("express", "4.18.2"), Dependencies.read(dir.resolve("package.json")).lock().direct());
    }

    @Test
    void readUsesShrinkwrap(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("package.json"), "{\"dependencies\": {\"express\": \"^4.18.0\"}}");
        Files.writeString(dir.resolve("npm-shrinkwrap.json"), EXPRESS);
        LockFiles.Lock lock = Dependencies.read(dir.resolve("package.json")).lock();
        assertEquals("npm-shrinkwrap.json", lock.file());
        assertEquals(Map.of("express", "4.18.2"), lock.direct());
    }

    @Test
    void readNotesYarn(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("package.json"), "{\"dependencies\": {\"express\": \"^4.18.0\"}}");
        Files.writeString(dir.resolve("yarn.lock"), "# yarn\n");
        assertEquals("yarn.lock isn't read yet; versions from package.json", Dependencies.read(dir.resolve("package.json")).lock().note());
    }

    @Test
    void readNoLockIsNull(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("package.json"), "{\"dependencies\": {\"express\": \"^4.18.0\"}}");
        assertNull(Dependencies.read(dir.resolve("package.json")).lock());
    }
}
