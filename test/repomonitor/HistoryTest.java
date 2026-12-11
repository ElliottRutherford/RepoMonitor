package repomonitor;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static repomonitor.History.Change.FIRST_CHECK;
import static repomonitor.History.Change.NEWLY_STALE;
import static repomonitor.History.Change.NEW_ERROR;
import static repomonitor.History.Change.NONE;
import static repomonitor.History.Change.RECOVERED;

/** Comparing runs, and saving/loading them. */
class HistoryTest {

    static final OffsetDateTime T0 = OffsetDateTime.of(2026, 11, 1, 13, 0, 0, 0, ZoneOffset.UTC);

    static History.Entry e(String repo, String status) {
        return new History.Entry(repo, status, false, "2026-01-01", "commit", "d \"quoted\"\nline2", "",
                status.equals("error") ? "GitHub API 404: x" : "", "detail with é and \"quotes\"\n\tand tabs",
                status.equals("stale") ? "fan/fork" : "", status.equals("stale") ? "3 commits ahead · 12 stars" : "",
                status.equals("stale") ? "a: deprecated: \"use b\"\nnow | b: 1 known vulnerability in pinned 1.0: GHSA-1" : "");
    }

    static History.Run run(int week, History.Entry... entries) {
        return new History.Run(T0.plusWeeks(week), 6, List.of(entries));
    }

    @Test
    void changesAgainstTheLastRun() {
        assertEquals(FIRST_CHECK, History.change(e("a/b", "stale"), List.of()));
        List<History.Run> wasActive = List.of(run(1, e("a/b", "active")));
        assertEquals(NEWLY_STALE, History.change(e("a/b", "stale"), wasActive));
        assertEquals(NONE, History.change(e("a/b", "active"), wasActive));
        assertEquals(NEW_ERROR, History.change(e("a/b", "error"), wasActive));
        List<History.Run> wasStale = List.of(run(1, e("a/b", "stale")));
        assertEquals(RECOVERED, History.change(e("a/b", "active"), wasStale));
        assertEquals(NONE, History.change(e("a/b", "stale"), wasStale));
        assertEquals(NONE, History.change(e("A/B", "stale"), wasStale), "names match case-insensitively");
    }

    @Test
    void aOneOffErrorInBetweenHidesNothing() {
        List<History.Run> staleThenError = List.of(run(2, e("a/b", "error")), run(1, e("a/b", "stale")));
        assertEquals(NONE, History.change(e("a/b", "stale"), staleThenError));
        assertEquals(RECOVERED, History.change(e("a/b", "active"), staleThenError));
        assertEquals(NONE, History.change(e("a/b", "error"), staleThenError));
        List<History.Run> activeThenError = List.of(run(2, e("a/b", "error")), run(1, e("a/b", "active")));
        assertEquals(NEWLY_STALE, History.change(e("a/b", "stale"), activeThenError));
    }

    @Test
    void runsWithoutTheRepoAreSkipped() {
        List<History.Run> gap = List.of(run(2, e("x/y", "active")), run(1, e("a/b", "stale")));
        assertEquals(NONE, History.change(e("a/b", "stale"), gap));
    }

    @Test
    void aRunWithAnotherWindowIsNotCompared() {
        History.Run at12 = new History.Run(T0.plusWeeks(2), 12, List.of(e("a/b", "active")));
        List<History.Run> earlier = History.sameWindow(List.of(at12, run(1, e("a/b", "stale"))), 6);
        assertEquals(NONE, History.change(e("a/b", "stale"), earlier), "not 'newly stale' after a 12-month run");
        assertEquals(FIRST_CHECK, History.change(e("a/b", "stale"), History.sameWindow(List.of(at12), 6)));
    }

    @Test
    void whatCountsAsWorse() {
        assertTrue(History.worse(NEWLY_STALE, e("a/b", "stale")));
        assertTrue(History.worse(NEW_ERROR, e("a/b", "error")));
        assertTrue(History.worse(FIRST_CHECK, e("a/b", "stale")));
        assertFalse(History.worse(FIRST_CHECK, e("a/b", "active")));
        assertFalse(History.worse(RECOVERED, e("a/b", "active")));
        assertFalse(History.worse(NONE, e("a/b", "stale")));
    }

    @Test
    void saveLoadPruneAndClear(@TempDir Path dir) throws Exception {
        History h = new History(dir);
        assertTrue(h.load().isEmpty());
        for (int w = 0; w < History.KEEP + 5; w++) {
            h.save(run(w, e("a/b", w % 2 == 0 ? "active" : "stale"), e("c/d", "error")));
        }
        h.save(run(0, e("dup/same-second", "active")));   // same timestamp as an earlier save: must not overwrite
        List<History.Run> loaded = h.load();
        assertEquals(History.KEEP, loaded.size());
        assertEquals(T0.plusWeeks(History.KEEP + 4), loaded.get(0).checkedAt(), "newest first");
        int last = History.KEEP + 4;
        assertEquals(e("a/b", last % 2 == 0 ? "active" : "stale"), loaded.get(0).find("a/b"), "exact round trip");
        assertEquals(loaded.size(), History.timeline("a/b", loaded).size());
        h.clear();
        assertTrue(h.load().isEmpty());
    }

    @Test
    void damagedFilesAreSkipped(@TempDir Path dir) throws Exception {
        History h = new History(dir);
        h.save(run(1, e("a/b", "stale")));
        Files.writeString(dir.resolve("run-99999999T999999Z.json"), "{ not json");
        assertEquals(1, h.load().size());
        try (Stream<Path> files = Files.list(dir)) {
            assertTrue(files.noneMatch(p -> p.toString().endsWith(".tmp")), "no temp files left behind");
        }
    }
    @Test
    void warningsRoundTrip(@TempDir Path dir) throws Exception {
        History h = new History(dir);
        h.save(run(1, e("a/b", "stale"), e("c/d", "active")));
        History.Run loaded = h.load().get(0);
        assertEquals("a: deprecated: \"use b\"\nnow | b: 1 known vulnerability in pinned 1.0: GHSA-1",
                loaded.find("a/b").warnings());
        assertEquals("", loaded.find("c/d").warnings());
    }

    @Test
    void oldFileWithoutWarnings(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("run-20261101T130000Z.json"), """
                {"checkedAt": "2026-11-01T13:00Z", "months": 6, "entries": [
                  {"repo": "a/b", "status": "stale", "archived": false, "lastUpkeep": "2026-01-01", "from": "commit",
                   "description": "", "verdict": "", "error": "", "detail": "", "fork": "", "forkNote": ""}]}
                """);
        History.Entry e = new History(dir).load().get(0).find("a/b");
        assertEquals("stale", e.status());
        assertEquals("", e.warnings());
    }
}
