package repomonitor;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Thin wrapper over the GitHub REST API, built only on the JDK's java.net.http. */
public class GitHubClient {

    private static final String API = "https://api.github.com";

    /** owner/name, optionally written as a github.com URL or with a trailing .git. */
    private static final Pattern REPO = Pattern.compile(
            "^(?:https?://)?(?:www\\.)?(?:github\\.com/)?([A-Za-z0-9-]+)/([A-Za-z0-9._-]+?)(?:\\.git)?/?$");

    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(15))
            .followRedirects(HttpClient.Redirect.NORMAL)   // renamed or transferred repos answer with 301
            .build();
    private final String token;

    private final String api;   // https://api.github.com, or a local fake server in tests

    public GitHubClient(String token) {
        this(token, API);
    }

    /** For tests: talk to a fake GitHub at apiBase (for example http://localhost:1234). */
    GitHubClient(String token, String apiBase) {
        this.token = token;
        this.api = apiBase;
    }

    /**
     * Turns user input such as "owner/repo", "https://github.com/owner/repo" or "owner/repo.git"
     * into "owner/repo". Throws IllegalArgumentException for anything else.
     */
    public static String normalizeRepo(String input) {
        Matcher m = REPO.matcher(input.strip());
        if (!m.matches() || m.group(2).equals(".") || m.group(2).equals("..")) {
            throw new IllegalArgumentException("\"" + input + "\" is not a repository name; use owner/name");
        }
        return m.group(1) + "/" + m.group(2);
    }

    /** "owner/*", or a github.com URL with only an owner: every repository of that user or org. */
    private static final Pattern OWNER = Pattern.compile(
            "^(?:(?:https?://)?(?:www\\.)?github\\.com/([A-Za-z0-9-]+)/?|([A-Za-z0-9-]+)/\\*)$");

    /**
     * Like normalizeRepo, but also accepts a whole owner ("owner/*" or "https://github.com/owner"),
     * returned as "owner/*".
     */
    public static String normalizeTarget(String input) {
        Matcher m = OWNER.matcher(input.strip());
        if (m.matches()) return (m.group(1) != null ? m.group(1) : m.group(2)) + "/*";
        try {
            return normalizeRepo(input);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("\"" + input + "\" is not a repository; use owner/name, "
                    + "or owner/* for every repository of a user or organization");
        }
    }

    /**
     * Lists every repository of a user or organization, sorted by name. Includes private repos the
     * token can see. Forks and archived repos are left out unless asked for.
     */
    public List<String> listOwnerRepos(String owner, boolean includeForks, boolean includeArchived)
            throws IOException, InterruptedException {
        String next;
        try {
            get("/orgs/" + owner);
            next = "/orgs/" + owner + "/repos?type=all&per_page=100";
        } catch (GitHubException e) {
            if (e.status != 404) throw e;   // 404 = not an organization, so try it as a user
            next = owner.equalsIgnoreCase(authenticatedLogin())
                    ? "/user/repos?affiliation=owner&visibility=all&per_page=100"   // your own, private included
                    : "/users/" + owner + "/repos?type=owner&per_page=100";
        }
        List<String> out = new ArrayList<>();
        try {
            while (next != null) {
                HttpResponse<String> res = send(next);
                if (Json.parse(res.body()) instanceof List<?> list) {
                    for (Object r : list) {
                        if (!includeForks && Json.bool(r, "fork")) continue;
                        if (!includeArchived && Json.bool(r, "archived")) continue;
                        out.add(Json.str(r, "full_name"));
                    }
                }
                next = nextPage(res);
            }
        } catch (GitHubException e) {
            if (e.status == 404) {
                throw new GitHubException(404, "No GitHub user or organization named \"" + owner + "\"");
            }
            throw e;
        }
        out.sort(String.CASE_INSENSITIVE_ORDER);
        return out;
    }

    /** The token's own login, or null if the token cannot say (fine-grained tokens may not). */
    private String authenticatedLogin() throws InterruptedException {
        if (token == null || token.isBlank()) return null;
        try {
            return Json.str(get("/user"), "login");
        } catch (IOException e) {
            return null;
        }
    }

    /** The rel="next" URL from a Link header, if it points back at the API. */
    private static String nextPage(HttpResponse<String> res) {
        String link = res.headers().firstValue("link").orElse("");
        Matcher m = Pattern.compile("<([^>]+)>;\\s*rel=\"next\"").matcher(link);
        return m.find() && m.group(1).startsWith(API + "/") ? m.group(1) : null;
    }

    // ---------- rate limit ----------

    private volatile int rateRemaining = -1;   // -1 until the first response arrives
    private volatile long rateReset;          // epoch seconds

    /** True once fewer than reserve core API requests are left in this hour. */
    public boolean nearRateLimit(int reserve) {
        int r = rateRemaining;
        return r >= 0 && r < reserve;
    }

    /** Local time when the hourly limit resets, e.g. "14:05". */
    public String rateResetTime() {
        return clockTime(Long.toString(rateReset));
    }

    /** Epoch seconds as a local "HH:MM". */
    private static String clockTime(String epochSeconds) {
        return java.time.Instant.ofEpochSecond(Math.max(0, parseLong(epochSeconds)))
                .atZone(java.time.ZoneId.systemDefault()).toLocalTime().withSecond(0).withNano(0).toString();
    }

    /** Fetches the repo's activity signals; RepoHealth applies the staleness rule to them. */
    public RepoHealth fetch(String fullName, int staleMonths) throws IOException, InterruptedException {
        Object repo = get("/repos/" + fullName);
        String path = "/repos/" + fullName;
        String branch = Json.str(repo, "default_branch");
        OffsetDateTime created = time(Json.str(repo, "created_at"));
        OffsetDateTime pushed = time(Json.str(repo, "pushed_at"));   // null if never pushed

        return new RepoHealth(
                Json.str(repo, "full_name").isEmpty() ? fullName : Json.str(repo, "full_name"),
                Json.str(repo, "description"),
                Json.bool(repo, "archived"),
                branch.isEmpty() ? "(default branch)" : branch,
                staleMonths,
                OffsetDateTime.now(ZoneOffset.UTC),
                created,
                pushed == null ? created : pushed,
                Json.integer(repo, "open_issues_count"),   // GitHub counts open PRs here too
                fetchCommits(path, branch),
                fetchLatestRelease(path),
                fetchMergedPrs(path),
                fetchMaintainerComments(path),
                fetchIssues(path),
                null);   // active forks: looked up later, and only for stale repos
    }

    /** The last 100 commits on the default branch, newest first, each marked as bot or person. */
    private List<RepoHealth.Commit> fetchCommits(String path, String branch) throws IOException, InterruptedException {
        List<RepoHealth.Commit> out = new ArrayList<>();
        String query = branch.isEmpty() ? "" : "&sha=" + URLEncoder.encode(branch, StandardCharsets.UTF_8);
        try {
            Object commits = get(path + "/commits?per_page=100" + query);
            if (commits instanceof List<?> list) {
                for (Object c : list) {
                    String name = Json.str(c, "commit", "author", "name");
                    // committer date = when it landed on the branch (author date can be much older)
                    OffsetDateTime when = time(Json.str(c, "commit", "committer", "date"));
                    if (when == null) when = time(Json.str(c, "commit", "author", "date"));
                    if (when == null) continue;
                    boolean bot = isBot(Json.at(c, "author"), name);
                    out.add(new RepoHealth.Commit(when, name, firstLine(Json.str(c, "commit", "message")), bot));
                }
            }
        } catch (GitHubException e) {
            if (e.status != 409) throw e;   // 409 = empty repository, so no commits
        }
        out.sort(Comparator.comparing(RepoHealth.Commit::date).reversed());
        return out;
    }

    /** Publish date of the latest full release, or null if there is none. */
    private OffsetDateTime fetchLatestRelease(String path) throws IOException, InterruptedException {
        try {
            Object release = get(path + "/releases/latest");
            OffsetDateTime t = time(Json.str(release, "published_at"));
            return t != null ? t : time(Json.str(release, "created_at"));
        } catch (GitHubException e) {
            if (e.status == 404) return null;   // no releases
            throw e;
        }
    }

    /** Merged pull requests opened by people, from the 100 most recently updated closed PRs. */
    private List<RepoHealth.MergedPr> fetchMergedPrs(String path) throws IOException, InterruptedException {
        List<RepoHealth.MergedPr> out = new ArrayList<>();
        Object prs;
        try {
            prs = get(path + "/pulls?state=closed&sort=updated&direction=desc&per_page=100");
        } catch (GitHubException e) {
            if (featureOff(e)) return out;   // pull requests are turned off for this repo
            throw e;
        }
        if (prs instanceof List<?> list) {
            for (Object pr : list) {
                OffsetDateTime merged = time(Json.str(pr, "merged_at"));
                if (merged == null || isBot(Json.at(pr, "user"), "")) continue;
                out.add(new RepoHealth.MergedPr(merged, Json.str(pr, "title")));
            }
        }
        return out;
    }

    /** Recent issue and PR comments written by the owner, org members or collaborators (not bots). */
    private List<RepoHealth.Comment> fetchMaintainerComments(String path) throws IOException, InterruptedException {
        List<RepoHealth.Comment> out = new ArrayList<>();
        Object comments;
        try {
            comments = get(path + "/issues/comments?sort=created&direction=desc&per_page=100");
        } catch (GitHubException e) {
            if (featureOff(e)) return out;   // issues are turned off for this repo
            throw e;
        }
        if (comments instanceof List<?> list) {
            for (Object c : list) {
                if (!MAINTAINER_ROLES.contains(Json.str(c, "author_association"))) continue;
                if (isBot(Json.at(c, "user"), "")) continue;
                OffsetDateTime when = time(Json.str(c, "created_at"));
                if (when != null) out.add(new RepoHealth.Comment(when, Json.str(c, "user", "login")));
            }
        }
        return out;
    }

    private List<RepoHealth.Issue> fetchIssues(String path) throws IOException, InterruptedException {
        List<RepoHealth.Issue> out = new ArrayList<>();
        Object issues;
        try {
            issues = get(path + "/issues?state=open&sort=updated&per_page=15");
        } catch (GitHubException e) {
            if (featureOff(e)) return out;   // issues are turned off for this repo
            throw e;
        }
        if (issues instanceof List<?> list) {
            for (Object i : list) {
                if (Json.has(i, "pull_request")) continue;   // the issues endpoint also returns PRs
                out.add(new RepoHealth.Issue(
                        Json.str(i, "title"),
                        Json.str(i, "created_at"),
                        Json.str(i, "updated_at"),
                        Json.integer(i, "comments")));
                if (out.size() == 5) break;
            }
        }
        return out;
    }

    /**
     * Forks of a repository where someone is still working, best first (see {@link Fork}). Looks at the
     * 100 most-starred forks, then compares up to {@link Fork#MAX_COMPARED} of them with the original to
     * drop forks that only mirror it. Costs 1 to 6 API calls.
     */
    public List<Fork> findActiveForks(String fullName, String defaultBranch, OffsetDateTime cutoff)
            throws IOException, InterruptedException {
        String path = "/repos/" + fullName;
        Object forks;
        try {
            forks = get(path + "/forks?sort=stargazers&per_page=100");
        } catch (GitHubException e) {
            if (featureOff(e)) return List.of();
            throw e;
        }
        List<Fork> all = new ArrayList<>();
        if (forks instanceof List<?> list) {
            for (Object f : list) {
                if (Json.bool(f, "disabled")) continue;
                all.add(new Fork(Json.str(f, "full_name"), Json.integer(f, "stargazers_count"),
                        time(Json.str(f, "created_at")), time(Json.str(f, "pushed_at")),
                        Json.bool(f, "archived"), Json.str(f, "default_branch"), Json.str(f, "description"), -1));
            }
        }
        List<Fork> compared = new ArrayList<>();
        for (Fork f : Fork.candidates(all, cutoff)) {
            compared.add(f.withAheadBy(aheadBy(path, defaultBranch, f)));
        }
        return Fork.keep(compared);
    }

    /** Commits on the fork's default branch missing from the original's, or -1 if GitHub cannot say. */
    private int aheadBy(String path, String baseBranch, Fork fork) throws InterruptedException {
        if (baseBranch.isEmpty() || baseBranch.startsWith("(") || fork.defaultBranch().isEmpty()) return -1;
        String owner = fork.fullName().substring(0, fork.fullName().indexOf('/'));
        // Same-network form: base...owner:branch picks that owner's fork of this repository.
        String spec = pathPart(baseBranch) + "..." + owner + ":" + pathPart(fork.defaultBranch());
        try {
            Object diff = get(path + "/compare/" + spec + "?per_page=1");
            return Json.has(diff, "ahead_by") ? Json.integer(diff, "ahead_by") : -1;
        } catch (IOException | RuntimeException e) {
            return -1;   // huge or unrelated histories time out or 404; keep the fork, just without a count
        }
    }

    /** Encodes a branch name for a URL path, keeping the slashes GitHub expects in branch names. */
    private static String pathPart(String branch) {
        return URLEncoder.encode(branch, StandardCharsets.UTF_8).replace("+", "%20").replace("%2F", "/");
    }

    /**
     * The repo itself was already found, so a 404 or 410 from one of its sub-resources means that
     * feature (issues, pull requests) is turned off, not that the repo is missing. torvalds/linux
     * is one example: it accepts neither on GitHub.
     */
    private static boolean featureOff(GitHubException e) {
        return e.status == 404 || e.status == 410;
    }

    /**
     * True for automation accounts: GitHub marks app accounts with type "Bot" and a "[bot]" suffix,
     * and some tools commit under a plain name without a linked account.
     */
    static boolean isBot(Object user, String name) {
        String login = Json.str(user, "login").toLowerCase(Locale.ROOT);
        String n = name.toLowerCase(Locale.ROOT);
        if (Json.str(user, "type").equals("Bot") || login.endsWith("[bot]") || n.endsWith("[bot]")) return true;
        for (String known : KNOWN_BOTS) {
            if (login.equals(known) || n.equals(known)) return true;
        }
        return false;
    }

    private static final Set<String> MAINTAINER_ROLES = Set.of("OWNER", "MEMBER", "COLLABORATOR");

    private static final List<String> KNOWN_BOTS = List.of(
            "dependabot", "renovate", "renovate-bot", "github-actions", "pre-commit-ci", "greenkeeper",
            "snyk-bot", "allcontributors", "imgbot", "mergify", "codecov", "semantic-release-bot");

    private static OffsetDateTime time(String iso) {
        if (iso == null || iso.isEmpty()) return null;
        try {
            return OffsetDateTime.parse(iso);
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    private static String firstLine(String text) {
        return text.lines().findFirst().orElse("");
    }

    private Object get(String path) throws IOException, InterruptedException {
        return Json.parse(send(path).body());
    }

    /** Retries after a rate-limit answer before giving up on a request. */
    static final int MAX_RETRIES = 2;
    /** Longest wait for one retry. Longer than this (the hourly limit used up) is reported, not waited out. */
    static final long MAX_WAIT_SECONDS = 120;

    /** Until when every request waits (epoch millis), so parallel checks back off together. */
    private volatile long pausedUntil;
    private volatile java.util.function.Consumer<String> notices = text -> {};

    /** Receives messages such as "GitHub asked to slow down; waiting 60 s". Called from worker threads. */
    public void onNotice(java.util.function.Consumer<String> listener) {
        this.notices = listener == null ? text -> {} : listener;
    }

    /**
     * How long to wait before retrying a request GitHub refused, following GitHub's guidance: obey
     * retry-after; if the hourly allowance is used up, wait for its reset; otherwise wait a minute,
     * doubling each time. Returns -1 when the request should not be retried (not a rate limit, too
     * many retries, or a wait longer than MAX_WAIT_SECONDS).
     *
     * @param retryAfter the retry-after header, or null; remaining/reset likewise (x-ratelimit-*)
     */
    static long retryDelaySeconds(int code, String message, String retryAfter, String remaining, String reset,
                                  int attempt, long nowEpochSeconds) {
        boolean limited = code == 429
                || code == 403 && ("0".equals(remaining) || message.toLowerCase(Locale.ROOT).contains("rate limit"));
        if (!limited || attempt >= MAX_RETRIES) return -1;
        long wait;
        if (retryAfter != null && parseLong(retryAfter) >= 0) {
            wait = parseLong(retryAfter);
        } else if ("0".equals(remaining) && reset != null && parseLong(reset) > 0) {
            wait = parseLong(reset) - nowEpochSeconds + 1;
        } else {
            wait = 60L << attempt;   // 60 s, then 120 s
        }
        wait = Math.max(1, wait);
        return wait > MAX_WAIT_SECONDS ? -1 : wait;
    }

    /** Sends a GET, waiting and retrying when GitHub asks the client to slow down. */
    private HttpResponse<String> send(String path) throws IOException, InterruptedException {
        for (int attempt = 0; ; attempt++) {
            long pause = pausedUntil - System.currentTimeMillis();
            if (pause > 0) Thread.sleep(pause);   // another check hit the limit: wait with it
            try {
                return sendOnce(path);
            } catch (RateLimitedException e) {
                long wait = retryDelaySeconds(e.status, e.apiMessage, e.retryAfter, e.remaining, e.reset, attempt,
                        System.currentTimeMillis() / 1000);
                if (wait < 0) throw e;
                synchronized (this) {
                    long until = System.currentTimeMillis() + wait * 1000;
                    if (until > pausedUntil) {
                        pausedUntil = until;
                        notices.accept("GitHub asked to slow down; waiting " + wait + " s before continuing...");
                    }
                }
            }
        }
    }

    /** A rate-limit refusal, with what is needed to decide whether and when to retry. */
    private static final class RateLimitedException extends GitHubException {
        private static final long serialVersionUID = 1L;
        final transient String apiMessage;
        final transient String retryAfter;
        final transient String remaining;
        final transient String reset;

        RateLimitedException(int status, String message, String apiMessage, HttpResponse<String> res) {
            super(status, message);
            this.apiMessage = apiMessage;
            this.retryAfter = res.headers().firstValue("retry-after").orElse(null);
            this.remaining = res.headers().firstValue("x-ratelimit-remaining").orElse(null);
            this.reset = res.headers().firstValue("x-ratelimit-reset").orElse(null);
        }
    }

    /** Sends a GET to an API path (or a full API URL from a Link header) and checks the status. */
    private HttpResponse<String> sendOnce(String path) throws IOException, InterruptedException {
        String url = path.startsWith("https://") ? path : api + path;
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url))
                .header("Accept", "application/vnd.github+json")
                .header("X-GitHub-Api-Version", "2022-11-28")
                .header("User-Agent", "repo-health-monitor")
                .timeout(Duration.ofSeconds(30))
                .GET();
        if (token != null && !token.isBlank()) b.header("Authorization", "Bearer " + token);
        HttpResponse<String> res = http.send(b.build(), HttpResponse.BodyHandlers.ofString());
        res.headers().firstValue("x-ratelimit-resource").ifPresent(resource -> {
            if (!resource.equals("core")) return;   // search, graphql etc. have their own budgets
            res.headers().firstValue("x-ratelimit-remaining").ifPresent(v -> rateRemaining = (int) parseLong(v));
            res.headers().firstValue("x-ratelimit-reset").ifPresent(v -> rateReset = parseLong(v));
        });
        int code = res.statusCode();
        if (code / 100 != 2) {
            String apiMessage = apiMessage(res);
            String message = explain(code, res, apiMessage);
            if (rateLimited(code, res, apiMessage)) throw new RateLimitedException(code, message, apiMessage, res);
            throw new GitHubException(code, message);
        }
        return res;
    }

    private static boolean rateLimited(int code, HttpResponse<String> res, String apiMessage) {
        boolean noneLeft = res.headers().firstValue("x-ratelimit-remaining").map("0"::equals).orElse(false);
        return code == 429 || code == 403 && (noneLeft || apiMessage.toLowerCase(Locale.ROOT).contains("rate limit"));
    }

    private static String apiMessage(HttpResponse<String> res) {
        try {
            return Json.str(Json.parse(res.body()), "message");
        } catch (RuntimeException e) {
            return "";   // body was not JSON
        }
    }

    private static long parseLong(String s) {
        try {
            return Long.parseLong(s.strip());
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /** A message a person can act on, instead of a bare status code. */
    private static String explain(int code, HttpResponse<String> res, String apiMessage) {
        boolean hourlyUsedUp = res.headers().firstValue("x-ratelimit-remaining").map("0"::equals).orElse(false);
        String hint;
        if (code == 401) hint = "the token was rejected (expired, revoked, or mistyped)";
        else if (hourlyUsedUp) hint = "the hourly GitHub API limit is used up; it resets at "
                + res.headers().firstValue("x-ratelimit-reset").map(GitHubClient::clockTime).orElse("the top of the hour");
        else if (rateLimited(code, res, apiMessage)) hint = "GitHub kept asking to slow down, even after waiting; "
                + "try again in a few minutes";
        else if (code == 403) hint = "the token is not allowed to read this repository";
        else if (code == 404) hint = "repository not found, or the token cannot see it (private repos need access)";
        else if (code / 100 == 5) hint = "GitHub had a server error; try again shortly";
        else hint = apiMessage.isEmpty() ? "unexpected response" : apiMessage;
        return "GitHub API " + code + ": " + hint;
    }

    public static class GitHubException extends IOException {
        private static final long serialVersionUID = 1L;
        public final int status;

        public GitHubException(int status, String message) {
            super(message);
            this.status = status;
        }
    }
}
