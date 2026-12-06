package repomonitor;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Runs a whole check, shared by the command line and the desktop app: expands owner/* targets into
 * repositories, checks a few at a time, stops before the GitHub rate limit runs out, and asks Claude
 * about stale repos only (a couple of requests at a time; a verdict on an active repo adds little).
 */
final class Checker {

    /** Repos checked at the same time. Low on purpose: GitHub also limits bursts of requests. */
    static final int PARALLEL = 4;
    /** Default cap on repos per run: about 6 API calls each keeps 300 repos inside the 5,000/hour limit of
     * a personal token (the built-in GitHub Actions token allows only 1,000). */
    static final int DEFAULT_MAX = 300;
    /** Most API calls one repo can take: 6 for the check, up to 6 more to find active forks if it is stale. */
    private static final int CALLS_PER_REPO = 12;
    /** Stop starting new repos when fewer API calls than this remain (PARALLEL repos in flight). */
    private static final int RATE_RESERVE = CALLS_PER_REPO * PARALLEL + 6;

    /** One repository's outcome. health is null when it could not be checked; summary/verdict when AI ran. */
    record Result(String repo, RepoHealth health, String error, String summary, String verdict) {
        boolean stale() { return health != null && health.stale(); }
    }

    /**
     * The whole run. notChecked counts repos dropped by the max cap. claudeProblem is set when Claude
     * was skipped part-way because of the Anthropic sign-in or account, else null.
     */
    record Report(List<Result> results, int notChecked, String claudeProblem) {
        long stale() { return results.stream().filter(Result::stale).count(); }
        long errors() { return results.stream().filter(r -> r.health() == null).count(); }
    }

    /** Progress callbacks. They run on worker threads; GUIs must hop to their own thread. */
    interface Listener {
        default void message(String text) {}
        default void started(int total) {}
        default void checked(Result result, int done, int total) {}
        default void askingModel(String repo) {}
        default void assessed(Result result) {}
    }

    private final GitHubClient github;
    private final ModelSummarizer model;   // null = no AI
    private final boolean lookForActiveForks;
    private final int months;
    private final boolean includeForks;
    private final boolean includeArchived;
    private final int max;

    /** Claude requests in flight at once. */
    private static final int MODEL_PARALLEL = 2;
    /** Set on the first sign-in or account failure; later stale repos are not sent to Claude. */
    private final AtomicReference<String> claudeProblem = new AtomicReference<>();

    /** anthropicKey may be null/blank: the SDK then uses ANTHROPIC_API_KEY or an `ant auth login` sign-in. */
    Checker(String githubToken, String anthropicKey, int months, boolean useAi, boolean lookForActiveForks,
            boolean includeForks, boolean includeArchived, int max) {
        this(new GitHubClient(githubToken), useAi ? new ModelSummarizer(anthropicKey) : null, months,
                lookForActiveForks, includeForks, includeArchived, max);
    }

    /** For tests: a GitHub client and Claude client of the caller's choosing (model null = no AI). */
    Checker(GitHubClient github, ModelSummarizer model, int months, boolean lookForActiveForks,
            boolean includeForks, boolean includeArchived, int max) {
        this.github = github;
        this.model = model;
        this.lookForActiveForks = lookForActiveForks;
        this.months = months;
        this.includeForks = includeForks;
        this.includeArchived = includeArchived;
        this.max = max;
    }

    /** targets are normalized: "owner/name" or "owner/*". Throws InterruptedException when cancelled. */
    Report run(List<String> targets, Listener listener) throws InterruptedException {
        github.onNotice(listener::message);
        List<Result> results = new ArrayList<>();
        Set<String> repos = new LinkedHashSet<>();
        for (String t : targets) {
            if (!t.endsWith("/*")) {
                repos.add(t);
                continue;
            }
            String owner = t.substring(0, t.length() - 2);
            listener.message("Listing repositories of " + owner + "...");
            try {
                List<String> found = github.listOwnerRepos(owner, includeForks, includeArchived);
                if (found.isEmpty()) {
                    results.add(new Result(t, null, "No repositories to check for " + owner
                            + (includeForks && includeArchived ? "" : " (forks and archived repos are skipped)"),
                            null, null));
                }
                repos.addAll(found);
            } catch (InterruptedException e) {
                throw e;
            } catch (Exception e) {
                results.add(new Result(t, null, e.getMessage(), null, null));
            }
        }

        List<String> list = new ArrayList<>(repos);
        int notChecked = Math.max(0, list.size() - max);
        if (notChecked > 0) list = list.subList(0, max);
        int total = list.size();
        listener.started(total);

        ExecutorService pool = Executors.newFixedThreadPool(PARALLEL, r -> {
            Thread t = new Thread(r, "repo-check");
            t.setDaemon(true);
            return t;
        });
        Semaphore modelTurn = new Semaphore(MODEL_PARALLEL);
        AtomicInteger done = new AtomicInteger();
        try {
            List<Future<Result>> futures = new ArrayList<>();
            for (String repo : list) {
                futures.add(pool.submit(() -> checkOne(repo, listener, modelTurn, done, total)));
            }
            for (Future<Result> f : futures) {
                try {
                    results.add(f.get());
                } catch (ExecutionException e) {   // checkOne catches everything else, so this is a bug
                    results.add(new Result("?", null, String.valueOf(e.getCause()), null, null));
                }
            }
        } finally {
            pool.shutdownNow();   // on cancel, interrupts requests still running
            if (model != null) model.close();
        }
        return new Report(results, notChecked, claudeProblem.get());
    }

    private Result checkOne(String repo, Listener listener, Semaphore modelTurn, AtomicInteger done, int total)
            throws InterruptedException {
        Result result;
        if (github.nearRateLimit(RATE_RESERVE)) {
            result = new Result(repo, null, "Skipped: GitHub API limit for this hour is nearly used up (resets at "
                    + github.rateResetTime() + ")", null, null);
        } else {
            try {
                result = new Result(repo, github.fetch(repo, months), null, null, null);
            } catch (InterruptedException e) {
                throw e;
            } catch (Exception e) {
                result = new Result(repo, null, e.getMessage(), null, null);
            }
        }
        if (lookForActiveForks && result.stale() && !github.nearRateLimit(RATE_RESERVE)) {
            result = new Result(repo, withActiveForks(result.health()), null, null, null);
        }
        listener.checked(result, done.incrementAndGet(), total);

        if (model != null && result.stale()) {
            modelTurn.acquire();
            try {
                String problem = claudeProblem.get();
                if (problem != null) {   // known not to work this run: don't pay for, or wait on, a failure
                    result = new Result(repo, result.health(), null, "Claude was not asked: " + problem, "");
                    listener.assessed(result);
                    return result;
                }
                listener.askingModel(repo);
                String summary;
                String verdict;
                try {
                    summary = model.summarize(result.health());
                    verdict = ModelSummarizer.verdictOf(summary);
                } catch (InterruptedException e) {
                    throw e;
                } catch (ModelSummarizer.AccountException e) {
                    summary = "Summary unavailable: " + e.getMessage();
                    verdict = "unavailable";
                    if (claudeProblem.compareAndSet(null, e.getMessage())) {
                        listener.message("Claude skipped for the rest of this check: " + e.getMessage());
                    }
                } catch (Exception e) {
                    summary = "Summary unavailable: " + e.getMessage();
                    verdict = "unavailable";
                }
                result = new Result(repo, result.health(), null, summary, verdict);
                listener.assessed(result);
            } finally {
                modelTurn.release();
            }
        }
        return result;
    }

    /** Before Claude is asked, so its verdict can take the forks into account. A failed lookup is not fatal. */
    private RepoHealth withActiveForks(RepoHealth h) throws InterruptedException {
        try {
            return h.withForks(github.findActiveForks(h.fullName(), h.defaultBranch(), h.cutoff()));
        } catch (InterruptedException e) {
            throw e;
        } catch (Exception e) {
            return h;   // forks stay "not looked up"
        }
    }
}
