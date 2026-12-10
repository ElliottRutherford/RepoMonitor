package repomonitor;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Reading package.json and turning npm's repository URLs into owner/name. */
class NpmRegistryTest {

    static NpmRegistry.Dependency dep(String name, String spec, boolean dev) {
        return new NpmRegistry.Dependency(name, spec, dev);
    }

    @Test
    void parsesBothSectionsInOrder() {
        String json = """
                {"name": "app",
                 "dependencies": {"a": "^1.0.0", "b": "~2"},
                 "devDependencies": {"c": "3", "a": "^1.0.0"}}""";
        assertEquals(List.of(dep("a", "^1.0.0", false), dep("b", "~2", false), dep("c", "3", true)),
                NpmRegistry.parse(json));
    }

    @Test
    void emptyAndMissingSectionsGiveNoDependencies() {
        assertTrue(NpmRegistry.parse("{}").isEmpty());
        assertTrue(NpmRegistry.parse("{\"name\": \"x\", \"dependencies\": {}}").isEmpty());
    }

    @Test
    void stripsByteOrderMark() {
        assertEquals(List.of(dep("a", "1", false)), NpmRegistry.parse("﻿{\"dependencies\":{\"a\":\"1\"}}"));
    }

    @Test
    void rejectsInvalidJson() {
        for (String bad : List.of("{ nope", "[1]", "")) {
            IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> NpmRegistry.parse(bad));
            assertTrue(e.getMessage().startsWith("Not a valid package.json"), e.getMessage());
        }
    }

    @Test
    void repoFromUrlForms() {
        for (String url : List.of("git+https://github.com/o/r.git", "git://github.com/o/r.git",
                "git@github.com:o/r.git", "https://github.com/o/r/tree/main/packages/x",
                "https://github.com/o/r#readme", "https://github.com/o/r/", "github:o/r", "o/r",
                "git+ssh://git@github.com/o/r.git", "https://www.github.com/o/r")) {
            assertEquals("o/r", NpmRegistry.repoFromUrl(url), url);
        }
        assertEquals("Owner/Repo", NpmRegistry.repoFromUrl("https://github.com/Owner/Repo.git"));
        for (String url : List.of("https://gitlab.com/o/r", "", "not a url", "https://github.com/o", "gitlab:o/r")) {
            assertNull(NpmRegistry.repoFromUrl(url), url);
        }
    }

    @Test
    void hostOfNonGitHub() {
        assertEquals("gitlab.com", NpmRegistry.hostOf("https://gitlab.com/o/r.git"));
        assertEquals("bitbucket.org", NpmRegistry.hostOf("git@bitbucket.org:o/r.git"));
        assertEquals("gitlab.com", NpmRegistry.hostOf("git+https://user@gitlab.com/o/r"));
        assertEquals("unknown", NpmRegistry.hostOf("???"));
    }
}
