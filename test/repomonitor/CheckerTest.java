package repomonitor;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** How a run treats Claude failures. GitHub and Claude are replaced by fakes. */
class CheckerTest {

    /** Every repo comes back stale; no network. */
    static final class StaleGitHub extends GitHubClient {
        StaleGitHub() {
            super("", "http://127.0.0.1:9");   // never contacted
        }

        @Override
        public RepoHealth fetch(String fullName, int staleMonths) {
            OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
            return new RepoHealth(fullName, "", false, "main", staleMonths, now, now.minusYears(5), now.minusYears(4),
                    0, List.of(), null, List.of(), List.of(), List.of(), null);
        }
    }

    /** Fails every call the given way and counts the calls. */
    static final class FailingClaude extends ModelSummarizer {
        final AtomicInteger calls = new AtomicInteger();
        final IOException failure;

        FailingClaude(IOException failure) {
            super("unused");
            this.failure = failure;
        }

        @Override
        public String summarize(RepoHealth h) throws IOException {
            calls.incrementAndGet();
            throw failure;
        }
    }

    static final List<String> REPOS = List.of("a/1", "a/2", "a/3", "a/4", "a/5", "a/6", "a/7", "a/8");

    @Test
    void anAccountProblemStopsFurtherClaudeCalls() throws Exception {
        FailingClaude claude = new FailingClaude(new ModelSummarizer.AccountException("no Anthropic sign-in found"));
        List<String> messages = new CopyOnWriteArrayList<>();
        Checker.Report report = new Checker(new StaleGitHub(), claude, 6, false, false, false, 100)
                .run(REPOS, new Checker.Listener() {
                    @Override public void message(String text) { messages.add(text); }
                });

        // Two requests can be in flight when the first failure arrives; after that, none.
        assertTrue(claude.calls.get() <= 2, "Claude was asked " + claude.calls.get() + " times");
        assertEquals("no Anthropic sign-in found", report.claudeProblem());
        assertEquals(1, messages.stream().filter(m -> m.startsWith("Claude skipped")).count(), messages.toString());
        long notAsked = report.results().stream()
                .filter(r -> r.summary().startsWith("Claude was not asked: no Anthropic sign-in found")).count();
        assertEquals(REPOS.size() - claude.calls.get(), notAsked);
        assertTrue(report.results().stream().allMatch(r -> r.health() != null), "the GitHub check itself still ran");
    }

    @Test
    void anOrdinaryFailureOnlyAffectsThatRepo() throws Exception {
        FailingClaude claude = new FailingClaude(new IOException("Claude is overloaded right now"));
        Checker.Report report = new Checker(new StaleGitHub(), claude, 6, false, false, false, 100)
                .run(REPOS, new Checker.Listener() {});
        assertEquals(REPOS.size(), claude.calls.get(), "every stale repo is still tried");
        assertNull(report.claudeProblem());
        assertTrue(report.results().stream().allMatch(r -> "unavailable".equals(r.verdict())));
    }
}
