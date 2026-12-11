package repomonitor;

import org.junit.jupiter.api.Test;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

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

    // ---------- Markdown report ----------

    static final OffsetDateTime NOW = OffsetDateTime.of(2026, 12, 10, 12, 0, 0, 0, ZoneOffset.UTC);

    /** A checked repo whose last commit by a person was daysAgo days ago (stale past 6 months). */
    static Checker.Result checked(String repo, int daysAgo, String verdict) {
        RepoHealth h = new RepoHealth(repo, "", false, "main", 6, NOW, NOW.minusYears(5), NOW.minusDays(daysAgo), 0,
                List.of(new RepoHealth.Commit(NOW.minusDays(daysAgo), "alice", "fix", false)), null,
                List.of(), List.of(), List.of(), null);
        return new Checker.Result(repo, h, null, verdict == null ? null : "summary", verdict);
    }

    static Checker.Result failed(String repo, String error) {
        return new Checker.Result(repo, null, error, null, null);
    }

    static Dependencies.Mapping mapping(String... repoAndNames) {
        Map<String, List<Dependencies.Dependency>> repos = new LinkedHashMap<>();
        for (int i = 0; i < repoAndNames.length; i += 2) {
            repos.computeIfAbsent(repoAndNames[i], k -> new java.util.ArrayList<>()).add(dep(repoAndNames[i + 1], false));
        }
        return new Dependencies.Mapping(repos, List.of(
                new Dependencies.Unmapped(dep("internal-lib", true), "not found on Maven Central")));
    }

    @Test
    void markdownTableOrderAndCounts() {
        Checker.Report report = new Checker.Report(List.of(
                checked("o/active", 10, null),
                checked("o/old", 900, "ABANDONED"),
                failed("o/gone", "GitHub API 404: not found"),
                checked("o/newold", 400, null)), 0, null);
        Dependencies.Mapping m = mapping("o/active", "g:active", "o/old", "g:old", "o/gone", "g:gone",
                "o/newold", "g:newold");
        String md = Main.markdown("pom.xml", report, 6, m, Set.of("g:newold", "g:active"));
        assertTrue(md.startsWith("## Dependency health: `pom.xml`\n"), md);
        assertTrue(md.contains("**1 dependency added in this change comes from a stale or unreachable repo.**"), md);
        assertTrue(md.contains("2 of 4 repos look unmaintained (no upkeep by a person in 6+ months), "
                + "1 could not be checked."), md);
        int newold = md.indexOf("[o/newold](https://github.com/o/newold)");
        int old = md.indexOf("[o/old](https://github.com/o/old)");
        int gone = md.indexOf("[o/gone](https://github.com/o/gone)");
        int active = md.indexOf("[o/active](https://github.com/o/active)");
        assertTrue(0 < newold && newold < old && old < gone && gone < active, md);
        assertTrue(md.contains("| g:newold **(new)** |"), md);
        assertTrue(md.contains("| g:active **(new)** |"), md);
        assertTrue(md.contains("AI: ABANDONED"), md);
        assertTrue(md.contains("<details><summary>1 dependency not checked</summary>"), md);
        assertTrue(md.contains("- `internal-lib` (dev): not found on Maven Central"), md);
    }

    @Test
    void markdownWithoutBaseline() {
        Checker.Report report = new Checker.Report(List.of(checked("o/active", 10, null)), 0, null);
        String md = Main.markdown("package.json", report, 6, mapping("o/active", "a"), null);
        assertFalse(md.contains("(new)"), md);
        assertFalse(md.contains("added in this change"), md);
        assertTrue(md.contains("0 of 1 repos look unmaintained"), md);
    }

    @Test
    void markdownEscapesCells() {
        Checker.Report report = new Checker.Report(List.of(
                checked("o/old", 900, "SLOW|MOVING\nsecond line"),
                failed("o/x", "bad | thing\nhappened")), 0, null);
        String md = Main.markdown("pom.xml", report, 6, mapping("o/old", "a", "o/x", "b"), null);
        assertTrue(md.contains("SLOW\\|MOVING second line"), md);
        assertTrue(md.contains("bad \\| thing happened"), md);

        Checker.Report html = new Checker.Report(List.of(checked("o/old", 900, "<!-- hides the rest <details>")), 0, null);
        String md2 = Main.markdown("pom.xml", html, 6, mapping("o/old", "a"), null);
        assertFalse(md2.contains("<!--"), md2);
        assertTrue(md2.contains("&lt;!-- hides the rest &lt;details>"), md2);
    }

    @Test
    void markdownWithNothingToCheck() {
        String md = Main.markdown("pom.xml", new Checker.Report(List.of(), 0, null), 6,
                new Dependencies.Mapping(Map.of(), List.of()), null);
        assertTrue(md.contains("No dependencies with a GitHub repository to check."), md);
        assertFalse(md.contains("| Repository |"), md);
    }

    @Test
    void failsOnNewOnlyForNewProblemRepos() {
        Checker.Report report = new Checker.Report(List.of(
                checked("o/old", 900, null), checked("o/fresh", 5, null), failed("o/gone", "404")), 0, null);
        Dependencies.Mapping m = mapping("o/old", "g:old", "o/fresh", "g:fresh", "o/gone", "g:gone",
                "o/old", "g:old-extra");
        assertFalse(Main.failsOnNew(report, m, Set.of("g:fresh")), "a new dependency on an active repo is fine");
        assertTrue(Main.failsOnNew(report, m, Set.of("g:gone")), "a new dependency on an unreachable repo fails");
        assertTrue(Main.failsOnNew(report, m, Set.of("g:old-extra")),
                "a new dependency on an already-used stale repo still adds a stale dependency");
        assertFalse(Main.failsOnNew(report, m, Set.of()));
    }

    @Test
    void markdownSaysOneDay() {
        Checker.Report report = new Checker.Report(List.of(checked("o/r", 1, null)), 0, null);
        String md = Main.markdown("pom.xml", report, 6, mapping("o/r", "a"), null);
        assertTrue(md.contains("(1 day)"), md);
    }

    /** A registry that could not be reached must not let the run pass. */
    @Test
    void lookupErrorsFailTheRun() {
        Checker.Report fine = new Checker.Report(List.of(checked("o/fresh", 5, null)), 0, null);
        Dependencies.Mapping outage = new Dependencies.Mapping(Map.of("o/fresh", List.of(dep("g:fresh", false))),
                List.of(new Dependencies.Unmapped(dep("g:down", false), "Maven Central error: 503"),
                        new Dependencies.Unmapped(dep("internal-lib", false), "not found on Maven Central")));
        assertTrue(Main.failsOnAny(fine, outage));
        assertFalse(Main.failsOnAny(fine, mapping("o/fresh", "g:fresh")), "not found is not an error");
        assertTrue(Main.failsOnNew(fine, outage, Set.of("g:down")), "a new dependency that could not be looked up");
        assertFalse(Main.failsOnNew(fine, outage, Set.of("internal-lib")));

        String md = Main.markdown("pom.xml", fine, 6, outage, Set.of("g:down"));
        assertTrue(md.contains("**1 dependency added in this change comes from a stale or unreachable repo.**"), md);
        assertTrue(md.contains("**1 dependency could not be looked up**"), md);
    }

    // ---------- changes since the last run ----------

    private static final java.time.LocalDate LAST = java.time.LocalDate.of(2026, 12, 3);

    @Test
    void markdownShowsChanges() {
        Checker.Report report = new Checker.Report(List.of(checked("o/old", 400, null), failed("o/gone", "GitHub API 404: not found"),
                checked("o/back", 10, null), checked("o/same", 500, null)), 0, null);
        Map<String, History.Change> changes = new LinkedHashMap<>();
        changes.put("o/old", History.Change.NEWLY_STALE);
        changes.put("o/gone", History.Change.NEW_ERROR);
        changes.put("o/back", History.Change.RECOVERED);
        changes.put("o/same", History.Change.NONE);
        String md = Main.markdown("pom.xml", report, 6, mapping("o/old", "g:old", "o/gone", "g:gone", "o/back", "g:back",
                "o/same", "g:same"), null, changes, LAST);
        assertTrue(md.contains("### What changed since the last run (2026-12-03)"), md);
        assertTrue(md.contains("- 🔴 Newly stale: [o/old](https://github.com/o/old) (g:old)"), md);
        assertTrue(md.contains("- ⚠️ New error: [o/gone](https://github.com/o/gone) (g:gone)"), md);
        assertTrue(md.contains("- 🟢 Recovered: [o/back](https://github.com/o/back) (g:back)"), md);
        assertTrue(!md.contains(": [o/same]"), md);
        assertTrue(md.indexOf("### What changed") < md.indexOf("| Status |"), md);
    }

    @Test
    void markdownNoChanges() {
        Checker.Report report = new Checker.Report(List.of(checked("o/a", 10, null)), 0, null);
        String md = Main.markdown("pom.xml", report, 6, mapping("o/a", "a"), null, Map.of("o/a", History.Change.NONE), LAST);
        assertTrue(md.contains("No changes since the last run (2026-12-03)."), md);
    }

    @Test
    void markdownFirstHistoryRun() {
        Checker.Report report = new Checker.Report(List.of(checked("o/a", 10, null)), 0, null);
        String md = Main.markdown("pom.xml", report, 6, mapping("o/a", "a"), null, Map.of("o/a", History.Change.FIRST_CHECK), null);
        assertTrue(md.contains("No earlier run with months = 6 in the saved history: changes since this run will show "
                + "from the next one."), md);
    }

    @Test
    void markdownWithoutHistory() {
        Checker.Report report = new Checker.Report(List.of(checked("o/a", 10, null)), 0, null);
        String md = Main.markdown("pom.xml", report, 6, mapping("o/a", "a"), null);
        assertTrue(!md.contains("What changed") && !md.contains("First run with history") && !md.contains("No changes since"), md);
    }

    @Test
    void changesFailOnLookupErrors() {
        Dependencies.Mapping outage = new Dependencies.Mapping(Map.of(), List.of(
                new Dependencies.Unmapped(dep("serde", false), "crates.io error: 500")));
        assertTrue(Main.failsOnChanges(false, outage));
        assertTrue(!Main.failsOnChanges(false, mapping("o/a", "a")));
        assertTrue(Main.failsOnChanges(true, null));
    }

    @Test
    void markdownNamesNewProblemDependencies() {
        Checker.Report report = new Checker.Report(List.of(checked("o/fresh", 10, null), checked("o/added", 400, null),
                failed("o/missing", "GitHub API 404: not found")), 0, null);
        Map<String, History.Change> changes = new LinkedHashMap<>();
        changes.put("o/fresh", History.Change.FIRST_CHECK);
        changes.put("o/added", History.Change.FIRST_CHECK);
        changes.put("o/missing", History.Change.FIRST_CHECK);
        String md = Main.markdown("pom.xml", report, 6, mapping("o/fresh", "g:fresh", "o/added", "g:added", "o/missing", "g:missing"),
                null, changes, LAST);
        assertTrue(md.contains("- 🔴 New, stale: [o/added](https://github.com/o/added) (g:added)"), md);
        assertTrue(md.contains("- ⚠️ New, error: [o/missing](https://github.com/o/missing) (g:missing)"), md);
        assertTrue(!md.contains(": [o/fresh]") && !md.contains("No changes since"), md);
    }
    // ---------- warnings ----------

    static Dependencies.Mapping warned() {
        Dependencies.Dependency lodash = dep("lodash", false);
        Dependencies.Dependency gone = dep("gone", false);
        Map<String, List<Dependencies.Dependency>> repos = new LinkedHashMap<>();
        repos.put("lodash/lodash", List.of(lodash));
        repos.put("o/quiet", List.of(dep("quiet", false)));
        return new Dependencies.Mapping(repos, List.of(new Dependencies.Unmapped(gone, "no repository listed")),
                Map.of(lodash, List.of("deprecated: use | es-toolkit",
                                "2 known vulnerabilities in pinned 4.17.15: GHSA-35jh-r3h4-6jhm, CVE-2021-23337"),
                        gone, List.of("discontinued")),
                null);
    }

    @Test
    void textShowsWarningLine() {
        Dependencies.Mapping m = warned();
        assertEquals("        warning: deprecated: use | es-toolkit; 2 known vulnerabilities in pinned 4.17.15: "
                + "GHSA-35jh-r3h4-6jhm, CVE-2021-23337", Main.warningLine(m, "lodash/lodash"));
        assertEquals("", Main.warningLine(m, "o/quiet"));
        assertEquals("", Main.warningLine(null, "o/quiet"));
    }

    @Test
    void summaryShowsUnmappedWarningsAndNote() {
        Dependencies.Mapping m = warned();
        assertEquals("""
                npm: 3 packages, 2 mapped to 2 repos, 1 not mapped:
                  gone  no repository listed  (discontinued)
                """, Main.depsSummary("npm", m));
        Dependencies.Mapping failed = new Dependencies.Mapping(m.repos(), List.of(), m.warnings(),
                "vulnerability check failed: OSV.dev answered 503");
        assertEquals("npm: 2 packages, 2 mapped to 2 repos.\nvulnerability check failed: OSV.dev answered 503\n",
                Main.depsSummary("npm", failed));
    }

    @Test
    void markdownWarningsColumnLinksOsv() {
        Checker.Report report = new Checker.Report(List.of(checked("lodash/lodash", 10, null),
                checked("o/quiet", 10, null)), 0, null);
        String md = Main.markdown("package.json", report, 6, warned(), null);
        assertTrue(md.contains("| Status | Repository | Dependency | Last upkeep | Warnings | Note |"), md);
        assertTrue(md.contains("`deprecated: use \\| es-toolkit`<br>2 known vulnerabilities in pinned 4.17.15: "
                + "[GHSA-35jh-r3h4-6jhm](https://osv.dev/vulnerability/GHSA-35jh-r3h4-6jhm), "
                + "[CVE-2021-23337](https://osv.dev/vulnerability/CVE-2021-23337) |"), md);
        assertTrue(md.contains("- `gone`: no repository listed (`discontinued`)"), md);
        Dependencies.Mapping failed = new Dependencies.Mapping(warned().repos(), List.of(), Map.of(),
                "vulnerability check failed: OSV.dev answered 503");
        String md2 = Main.markdown("package.json", report, 6, failed, null);
        assertTrue(md2.contains("Vulnerability check failed: OSV.dev answered 503.\n"), md2);
    }
    @Test
    void markdownDeprecationTextCannotMentionOrLink() {
        Dependencies.Dependency d = dep("old", false);
        Dependencies.Mapping m = new Dependencies.Mapping(Map.of("o/old", List.of(d)), List.of(),
                Map.of(d, List.of("deprecated: use @babel/core, see #12 and ![x](http://t/x) `now` | <b>")), null);
        Checker.Report report = new Checker.Report(List.of(checked("o/old", 10, null)), 0, null);
        String md = Main.markdown("package.json", report, 6, m, null);
        assertTrue(md.contains("| `deprecated: use @babel/core, see #12 and ![x](http://t/x) 'now' \\| <b>` |"), md);
    }

    static LockFiles.Locked pulled(String name, String version, boolean dev, String... via) {
        return new LockFiles.Locked(name, version, List.of(via), dev);
    }

    static Dependencies.Mapping locked(LockFiles.Lock lock, List<Dependencies.Vulnerable> found) {
        return new Dependencies.Mapping(Map.of("expressjs/express", List.of(dep("express", false))), List.of(), Map.of(), null, lock, found);
    }

    static final LockFiles.Lock NPM_LOCK = new LockFiles.Lock("package-lock.json", Map.of("express", "4.18.2"),
            List.of(pulled("qs", "6.5.2", false, "express"), pulled("ok", "1.0.0", false, "express")), null);

    @Test
    void summaryNamesLockFile() {
        assertEquals("npm: 1 package, 1 mapped to 1 repo (versions from package-lock.json, 2 more packages in it).\n",
                Main.depsSummary("npm", locked(NPM_LOCK, List.of())));
    }

    @Test
    void summaryShowsLockNote() {
        LockFiles.Lock bad = LockFiles.Lock.problem("package-lock.json", "package-lock.json couldn't be read (Unexpected end of input); versions from package.json");
        assertEquals("npm: 1 package, 1 mapped to 1 repo.\n"
                + "package-lock.json couldn't be read (Unexpected end of input); versions from package.json\n",
                Main.depsSummary("npm", locked(bad, List.of())));
    }

    @Test
    void transitiveLinesFormat() {
        Dependencies.Mapping m = locked(NPM_LOCK, List.of(
                new Dependencies.Vulnerable(pulled("qs", "6.5.2", false, "express"), List.of("GHSA-1", "GHSA-2")),
                new Dependencies.Vulnerable(pulled("minimist", "0.0.8", true, "a", "b", "c", "d"), List.of("GHSA-3")),
                new Dependencies.Vulnerable(pulled("async", "2.6.0", false), List.of("GHSA-4"))));
        assertEquals(List.of("qs 6.5.2 (via express): 2 known vulnerabilities: GHSA-1, GHSA-2",
                "minimist 0.0.8 (via a, b, c and 1 more) (dev): 1 known vulnerability: GHSA-3",
                "async 2.6.0 (pulled in by a dependency): 1 known vulnerability: GHSA-4"), Main.transitiveLines(m));
        assertEquals(List.of("No known vulnerabilities in the 2 packages your dependencies pull in."),
                Main.transitiveLines(locked(NPM_LOCK, List.of())));
        assertEquals(List.of(), Main.transitiveLines(locked(null, List.of())));
    }

    @Test
    void markdownTransitiveSectionCappedAt50() {
        List<Dependencies.Vulnerable> found = new java.util.ArrayList<>();
        for (int i = 0; i < 53; i++) found.add(new Dependencies.Vulnerable(pulled("@s/p" + i, "1.0.0", false, "express"), List.of("GHSA-x" + i)));
        Checker.Report report = new Checker.Report(List.of(checked("expressjs/express", 10, null)), 0, null);
        String md = Main.markdown("package.json", report, 6, locked(NPM_LOCK, found), null);
        assertTrue(md.contains("\n### Vulnerable packages pulled in by your dependencies\n\n"
                + "- `@s/p0 1.0.0 (via express)`: 1 known vulnerability: [GHSA-x0](https://osv.dev/vulnerability/GHSA-x0)\n"), md);
        assertTrue(md.contains("`@s/p49 1.0.0"), md);
        assertFalse(md.contains("`@s/p50 1.0.0"), md);
        assertTrue(md.contains("- and 3 more\n"), md);
    }

    @Test
    void markdownNoTransitiveFindings() {
        Checker.Report report = new Checker.Report(List.of(checked("expressjs/express", 10, null)), 0, null);
        String md = Main.markdown("package.json", report, 6, locked(NPM_LOCK, List.of()), null);
        assertTrue(md.contains("\nNo known vulnerabilities in the 2 packages your dependencies pull in.\n"), md);
        assertFalse(md.contains("### Vulnerable packages"), md);
    }

    @Test
    void markdownLockedLinksAndLockNote() {
        Dependencies.Dependency express = dep("express", false);
        LockFiles.Lock bad = LockFiles.Lock.problem("package-lock.json", "package-lock.json is lockfileVersion 1, which isn't read; npm 7 or later writes a newer one");
        Dependencies.Mapping m = new Dependencies.Mapping(Map.of("expressjs/express", List.of(express)), List.of(),
                Map.of(express, List.of("1 known vulnerability in locked 4.18.2: GHSA-9")), null, bad, List.of());
        Checker.Report report = new Checker.Report(List.of(checked("expressjs/express", 10, null)), 0, null);
        String md = Main.markdown("package.json", report, 6, m, null);
        assertTrue(md.contains("1 known vulnerability in locked 4.18.2: [GHSA-9](https://osv.dev/vulnerability/GHSA-9)"), md);
        assertTrue(md.contains("package-lock.json is lockfileVersion 1, which isn't read; npm 7 or later writes a newer one.\n"), md);
    }
}
