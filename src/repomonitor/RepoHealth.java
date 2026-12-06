package repomonitor;

import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

/**
 * Everything we learn about one repository from the GitHub REST API, plus the staleness rule.
 *
 * A repo counts as active if a person did something that shows upkeep within the window:
 * a commit to the default branch, a release, a merged pull request, or a maintainer comment.
 * Bot activity (Dependabot, Renovate, GitHub Actions...) and pushes to other branches do not count.
 */
public record RepoHealth(
        String fullName,
        String description,
        boolean archived,
        String defaultBranch,
        int staleMonths,
        OffsetDateTime checkedAt,
        OffsetDateTime createdAt,
        OffsetDateTime pushedAt,          // last push to any branch, by anyone; shown for reference only
        int openIssueCount,
        List<Commit> recentCommits,       // newest first, default branch
        OffsetDateTime latestRelease,     // null if the repo has no releases
        List<MergedPr> mergedPrs,         // merged PRs opened by people, not bots
        List<Comment> maintainerComments, // issue/PR comments by owners, members and collaborators
        List<Issue> openIssues,
        List<Fork> activeForks) {         // forks still worked on, best first; null when not looked up

    /** The same data with the active forks filled in (they are only looked up for stale repos). */
    public RepoHealth withForks(List<Fork> forks) {
        return new RepoHealth(fullName, description, archived, defaultBranch, staleMonths, checkedAt, createdAt,
                pushedAt, openIssueCount, recentCommits, latestRelease, mergedPrs, maintainerComments, openIssues,
                forks);
    }

    public record Commit(OffsetDateTime date, String author, String message, boolean bot) {}

    public record MergedPr(OffsetDateTime mergedAt, String title) {}

    public record Comment(OffsetDateTime createdAt, String author) {}

    public record Issue(String title, String createdAt, String updatedAt, int comments) {}

    /** One kind of evidence that someone is looking after the repo, and when it last happened. */
    public record Signal(String kind, OffsetDateTime at) {}

    // ---------- the staleness rule ----------

    public OffsetDateTime cutoff() {
        return checkedAt.minusMonths(staleMonths);
    }

    public Optional<Commit> lastHumanCommit() {
        return recentCommits.stream().filter(c -> !c.bot()).max(Comparator.comparing(Commit::date));
    }

    public Optional<MergedPr> lastMergedPr() {
        return mergedPrs.stream().max(Comparator.comparing(MergedPr::mergedAt));
    }

    public Optional<Comment> lastMaintainerComment() {
        return maintainerComments.stream().max(Comparator.comparing(Comment::createdAt));
    }

    /** Every signal found, newest first. */
    public List<Signal> signals() {
        List<Signal> s = new ArrayList<>();
        lastHumanCommit().ifPresent(c -> s.add(new Signal("commit", c.date())));
        if (latestRelease != null) s.add(new Signal("release", latestRelease));
        lastMergedPr().ifPresent(p -> s.add(new Signal("merged PR", p.mergedAt())));
        lastMaintainerComment().ifPresent(c -> s.add(new Signal("maintainer comment", c.createdAt())));
        s.sort(Comparator.comparing(Signal::at).reversed());
        return s;
    }

    /** The most recent sign of upkeep, or the creation date if there is none at all. */
    public Signal lastActivity() {
        List<Signal> s = signals();
        return s.isEmpty() ? new Signal("created (no other activity)", createdAt) : s.get(0);
    }

    public long daysSinceActivity() {
        return ChronoUnit.DAYS.between(lastActivity().at(), checkedAt);
    }

    public boolean stale() {
        return lastActivity().at().isBefore(cutoff());
    }

    // ---------- counts inside the window, for the report ----------

    public long humanCommitsInWindow() {
        return recentCommits.stream().filter(c -> !c.bot() && c.date().isAfter(cutoff())).count();
    }

    public long botCommitsInWindow() {
        return recentCommits.stream().filter(c -> c.bot() && c.date().isAfter(cutoff())).count();
    }

    public Set<String> humanAuthorsInWindow() {
        return recentCommits.stream().filter(c -> !c.bot() && c.date().isAfter(cutoff()))
                .map(Commit::author).collect(Collectors.toCollection(TreeSet::new));
    }

    public long mergedPrsInWindow() {
        return mergedPrs.stream().filter(p -> p.mergedAt().isAfter(cutoff())).count();
    }

    public long maintainerCommentsInWindow() {
        return maintainerComments.stream().filter(c -> c.createdAt().isAfter(cutoff())).count();
    }

    // ---------- report ----------

    /** Plain-text summary of the data. Used for the GUI detail pane and as the model prompt. */
    public String toReport() {
        String window = "last " + staleMonths + " month" + (staleMonths == 1 ? "" : "s");
        Signal last = lastActivity();
        StringBuilder sb = new StringBuilder();
        sb.append("Repository: ").append(fullName).append('\n');
        sb.append("Description: ").append(description.isBlank() ? "(none)" : description).append('\n');
        sb.append("Archived: ").append(archived).append('\n');
        sb.append("Last sign of upkeep: ").append(date(last.at())).append(" (").append(daysSinceActivity())
          .append(" days ago, ").append(last.kind()).append(") -> ").append(stale() ? "STALE" : "active")
          .append(" for a ").append(staleMonths).append("-month window\n");

        sb.append("\nSignals (bots excluded):\n");
        sb.append("  Last commit by a person on ").append(defaultBranch).append(": ")
          .append(lastHumanCommit().map(c -> date(c.date()) + " by " + c.author())
                  .orElse(recentCommits.isEmpty() ? "none (no commits)"
                          : "none among the last " + recentCommits.size() + " commits"))
          .append('\n');
        sb.append("  Latest release: ").append(latestRelease == null ? "none" : date(latestRelease)).append('\n');
        sb.append("  Last merged PR: ").append(lastMergedPr().map(p -> date(p.mergedAt())).orElse("none found"))
          .append(" (").append(mergedPrsInWindow()).append(" merged in the ").append(window).append(")\n");
        sb.append("  Last maintainer comment on an issue or PR: ")
          .append(lastMaintainerComment().map(c -> date(c.createdAt()) + " by " + c.author()).orElse("none found"))
          .append(" (").append(maintainerCommentsInWindow()).append(" in the ").append(window).append(")\n");
        sb.append("  For reference, last push to any branch (bots included): ").append(date(pushedAt)).append('\n');

        Set<String> authors = humanAuthorsInWindow();
        sb.append("\nCommits on ").append(defaultBranch).append(" in the ").append(window)
          .append(" (of the last ").append(recentCommits.size()).append(" checked): ")
          .append(humanCommitsInWindow()).append(" by people")
          .append(authors.isEmpty() ? "" : " (" + String.join(", ", authors) + ")")
          .append(", ").append(botCommitsInWindow()).append(" by bots\n");
        sb.append("Open issues + PRs (GitHub count): ").append(openIssueCount).append('\n');

        sb.append("\nMost recent commits:\n");
        if (recentCommits.isEmpty()) sb.append("  (none)\n");
        for (Commit c : recentCommits.subList(0, Math.min(5, recentCommits.size()))) {
            sb.append("  - ").append(date(c.date())).append(" | ").append(c.author())
              .append(c.bot() && !c.author().endsWith("[bot]") ? " [bot]" : "").append(" | ").append(c.message()).append('\n');
        }

        sb.append("\nMost recently updated open issues (pull requests excluded):\n");
        if (openIssues.isEmpty()) sb.append("  (none)\n");
        for (Issue i : openIssues) {
            sb.append("  - \"").append(i.title()).append("\" opened ").append(i.createdAt())
              .append(", last updated ").append(i.updatedAt())
              .append(", ").append(i.comments()).append(" comments\n");
        }

        if (activeForks != null) {
            sb.append("\nActive forks (of the 100 most-starred forks: pushed in the ").append(window)
              .append(" and not just a copy of this repo):\n");
            if (activeForks.isEmpty()) sb.append("  (none found)\n");
            for (Fork f : activeForks) {
                sb.append("  - ").append(f.fullName()).append(": ").append(f.note())
                  .append(f.description().isBlank() ? "" : " | " + f.description()).append('\n');
            }
        }
        return sb.toString();
    }

    private static String date(OffsetDateTime t) {
        return t == null ? "unknown" : t.toLocalDate().toString();
    }
}
