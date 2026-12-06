package repomonitor;

import org.junit.jupiter.api.Test;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Which forks count as active, and in what order. */
class ForkTest {

    static final OffsetDateTime NOW = OffsetDateTime.of(2026, 12, 6, 12, 0, 0, 0, ZoneOffset.UTC);
    static final OffsetDateTime CUTOFF = NOW.minusMonths(6);

    static Fork fork(String name, int stars, int createdDaysAgo, int pushedDaysAgo) {
        return new Fork(name, stars, NOW.minusDays(createdDaysAgo), NOW.minusDays(pushedDaysAgo),
                false, "main", "", -1);
    }

    @Test
    void aForkNeverPushedToIsNotActive() {
        // GitHub keeps the original's push date on a fresh fork, so it is at or before creation.
        assertFalse(fork("a/copy", 50, 10, 400).recentlyWorkedOn(CUTOFF));
        assertFalse(fork("a/copy", 50, 10, 10).recentlyWorkedOn(CUTOFF));
        assertTrue(fork("a/work", 50, 300, 10).recentlyWorkedOn(CUTOFF));
    }

    @Test
    void oldPushesAndArchivedForksDoNotCount() {
        assertFalse(fork("a/old", 50, 900, 300).recentlyWorkedOn(CUTOFF));
        Fork archived = new Fork("a/arch", 50, NOW.minusDays(300), NOW.minusDays(5), true, "main", "", -1);
        assertFalse(archived.recentlyWorkedOn(CUTOFF));
    }

    @Test
    void candidatesAreRankedByStarsThenRecency() {
        List<Fork> c = Fork.candidates(List.of(
                fork("a/few-stars", 3, 300, 1),
                fork("b/popular-older", 90, 300, 40),
                fork("c/popular-newer", 90, 300, 2),
                fork("d/never-pushed", 500, 10, 400),
                fork("e/x", 3, 300, 3), fork("f/x", 3, 300, 4), fork("g/x", 3, 300, 5),
                fork("h/personal-copy", Fork.MIN_STARS - 1, 300, 1)), CUTOFF);
        assertEquals(Fork.MAX_COMPARED, c.size());
        assertEquals(List.of("c/popular-newer", "b/popular-older", "a/few-stars", "e/x", "f/x"),
                c.stream().map(Fork::fullName).toList());
    }

    @Test
    void mirrorsAreDroppedButUnknownCountsStay() {
        List<Fork> kept = Fork.keep(List.of(
                fork("a/mirror", 9, 300, 1).withAheadBy(0),
                fork("b/unknown", 8, 300, 1).withAheadBy(-1),
                fork("c/ahead", 7, 300, 1).withAheadBy(12),
                fork("d/ahead", 6, 300, 1).withAheadBy(1),
                fork("e/ahead", 5, 300, 1).withAheadBy(4)));
        assertEquals(List.of("b/unknown", "c/ahead", "d/ahead"), kept.stream().map(Fork::fullName).toList());
    }

    @Test
    void notes() {
        assertEquals("12 commits ahead · 1.2k stars · pushed 2026-12-04", fork("a/b", 1234, 300, 2).withAheadBy(12).note());
        assertEquals("1 commit ahead · 1 star · pushed 2026-12-04", fork("a/b", 1, 300, 2).withAheadBy(1).note());
        assertEquals("2k stars · pushed 2026-12-04", fork("a/b", 2000, 300, 2).note());
    }

    @Test
    void reportListsForksOnlyWhenLookedUp() {
        RepoHealth notLooked = RepoHealthTest.repo(List.of(), null, List.of(), List.of());
        assertFalse(notLooked.toReport().contains("Active forks"));
        assertTrue(notLooked.withForks(List.of()).toReport().contains("Active forks (of the 100 most-starred"));
        assertTrue(notLooked.withForks(List.of()).toReport().contains("(none found)"));
        String report = notLooked.withForks(List.of(fork("fan/lib", 40, 300, 2).withAheadBy(3))).toReport();
        assertTrue(report.contains("  - fan/lib: 3 commits ahead · 40 stars · pushed"));
    }
}
