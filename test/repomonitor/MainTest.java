package repomonitor;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** The npm summary the command line prints before checking. */
class MainTest {

    static NpmRegistry.Dependency dep(String name, boolean dev) {
        return new NpmRegistry.Dependency(name, "1", dev);
    }

    @Test
    void npmSummaryListsWhatCouldNotBeMapped() {
        Map<String, List<NpmRegistry.Dependency>> repos = new LinkedHashMap<>();
        repos.put("expressjs/express", List.of(dep("express", false)));
        repos.put("babel/babel", List.of(dep("@babel/core", true), dep("@babel/parser", true)));
        NpmRegistry.Mapping m = new NpmRegistry.Mapping(repos, List.of(
                new NpmRegistry.Unmapped(dep("local", false), "local or non-registry dependency"),
                new NpmRegistry.Unmapped(dep("lab", true), "repository not on GitHub: gitlab.com")));
        assertEquals("""
                npm: 5 packages, 3 mapped to 2 repos, 2 not mapped:
                  local  local or non-registry dependency
                  lab (dev)  repository not on GitHub: gitlab.com
                """, Main.npmSummary(m));
    }

    @Test
    void npmSummaryWhenEverythingMapped() {
        NpmRegistry.Mapping m = new NpmRegistry.Mapping(Map.of("o/r", List.of(dep("r", false))), List.of());
        assertEquals("npm: 1 package, 1 mapped to 1 repo.\n", Main.npmSummary(m));
    }
}
