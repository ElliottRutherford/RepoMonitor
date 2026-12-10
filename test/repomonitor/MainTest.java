package repomonitor;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** The npm summary the command line prints before checking. */
class MainTest {

    static Dependencies.Dependency dep(String name, boolean dev) {
        return new Dependencies.Dependency(name, "1", dev);
    }

    @Test
    void npmSummaryListsWhatCouldNotBeMapped() {
        Map<String, List<Dependencies.Dependency>> repos = new LinkedHashMap<>();
        repos.put("expressjs/express", List.of(dep("express", false)));
        repos.put("babel/babel", List.of(dep("@babel/core", true), dep("@babel/parser", true)));
        Dependencies.Mapping m = new Dependencies.Mapping(repos, List.of(
                new Dependencies.Unmapped(dep("local", false), "local or non-registry dependency"),
                new Dependencies.Unmapped(dep("lab", true), "repository not on GitHub: gitlab.com")));
        assertEquals("""
                npm: 5 packages, 3 mapped to 2 repos, 2 not mapped:
                  local  local or non-registry dependency
                  lab (dev)  repository not on GitHub: gitlab.com
                """, Main.depsSummary("npm", m));
    }

    @Test
    void npmSummaryWhenEverythingMapped() {
        Dependencies.Mapping m = new Dependencies.Mapping(Map.of("o/r", List.of(dep("r", false))), List.of());
        assertEquals("npm: 1 package, 1 mapped to 1 repo.\n", Main.depsSummary("npm", m));
    }

    @Test
    void mavenSummarySaysDependencies() {
        Map<String, List<Dependencies.Dependency>> repos = new LinkedHashMap<>();
        repos.put("o/a", List.of(dep("o:a", false), dep("o:a2", false)));
        repos.put("o/b", List.of(dep("o:b", true)));
        Dependencies.Mapping m = new Dependencies.Mapping(repos, List.of(
                new Dependencies.Unmapped(dep("org.a:$v", false), "name set by a variable")));
        assertEquals("""
                maven: 4 dependencies, 3 mapped to 2 repos, 1 not mapped:
                  org.a:$v  name set by a variable
                """, Main.depsSummary("maven", m));
    }
}
