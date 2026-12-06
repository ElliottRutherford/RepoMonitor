package repomonitor;

import org.junit.jupiter.api.Test;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The staleness rule: upkeep by people within the window, bots ignored. */
class RepoHealthTest {

    static final OffsetDateTime NOW = OffsetDateTime.of(2026, 12, 6, 12, 0, 0, 0, ZoneOffset.UTC);

    static OffsetDateTime ago(int days) {
        return NOW.minusDays(days);
    }

    static RepoHealth repo(List<RepoHealth.Commit> commits, OffsetDateTime release,
                           List<RepoHealth.MergedPr> prs, List<RepoHealth.Comment> comments) {
        return new RepoHealth("o/r", "", false, "main", 6, NOW, ago(2000), ago(1), 0,
                commits, release, prs, comments, List.of(), null);
    }

    static RepoHealth.Commit person(int daysAgo) {
        return new RepoHealth.Commit(ago(daysAgo), "alice", "fix", false);
    }

    static RepoHealth.Commit bot(int daysAgo) {
        return new RepoHealth.Commit(ago(daysAgo), "dependabot[bot]", "bump", true);
    }

    @Test
    void botCommitsDoNotKeepARepoAlive() {
        RepoHealth h = repo(List.of(bot(2), bot(9), person(400)), null, List.of(), List.of());
        assertTrue(h.stale());
        assertEquals("commit", h.lastActivity().kind());
        assertEquals(400, h.daysSinceActivity());
        assertEquals(2, h.botCommitsInWindow());
        assertEquals(0, h.humanCommitsInWindow());
    }

    @Test
    void eachSignalCountsAsUpkeep() {
        assertFalse(repo(List.of(), null, List.of(), List.of(new RepoHealth.Comment(ago(7), "m"))).stale());
        assertFalse(repo(List.of(), ago(30), List.of(), List.of()).stale());
        assertFalse(repo(List.of(), null, List.of(new RepoHealth.MergedPr(ago(10), "t")), List.of()).stale());
        assertFalse(repo(List.of(person(10)), null, List.of(), List.of()).stale());
    }

    @Test
    void noSignalsFallsBackToCreationDate() {
        RepoHealth h = repo(List.of(), null, List.of(), List.of());
        assertTrue(h.stale());
        assertTrue(h.lastActivity().kind().startsWith("created"));
    }

    @Test
    void windowBoundary() {
        OffsetDateTime edge = NOW.minusMonths(6);
        assertFalse(repo(List.of(new RepoHealth.Commit(edge.plusDays(1), "a", "x", false)), null, List.of(), List.of()).stale());
        assertTrue(repo(List.of(new RepoHealth.Commit(edge.minusDays(1), "a", "x", false)), null, List.of(), List.of()).stale());
    }

    @Test
    void newestSignalWins() {
        RepoHealth h = repo(List.of(person(50)), ago(20), List.of(new RepoHealth.MergedPr(ago(90), "t")),
                List.of(new RepoHealth.Comment(ago(5), "m")));
        assertEquals("maintainer comment", h.lastActivity().kind());
        assertEquals(4, h.signals().size());
    }

    @Test
    void reportMarksBotsOnce() {
        String report = repo(List.of(bot(2), person(400)), null, List.of(), List.of()).toReport();
        assertTrue(report.contains("dependabot[bot] | bump"));
        assertFalse(report.contains("[bot] [bot]"));
    }
}
