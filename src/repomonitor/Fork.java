package repomonitor;

import java.time.OffsetDateTime;
import java.util.Comparator;
import java.util.List;

/**
 * A fork of a stale repository where someone is still working: pushed to within the staleness window,
 * after the fork was made, and (when GitHub could compare them) with commits the original does not have.
 *
 * @param aheadBy commits on the fork's default branch that the original's default branch lacks, or -1
 *                when GitHub could not compare the two (very large or diverged histories)
 */
public record Fork(String fullName, int stars, OffsetDateTime createdAt, OffsetDateTime pushedAt,
                   boolean archived, String defaultBranch, String description, int aheadBy) {

    /** At most this many forks are compared with the original (one API call each). */
    static final int MAX_COMPARED = 5;
    /** Fewer stars than this means a personal copy (tutorial forks, experiments), not one others use. */
    static final int MIN_STARS = 3;
    /** Forks reported per repository. */
    static final int MAX_SHOWN = 3;

    /**
     * Someone pushed to it within the window, and that push came after the fork was created. A fork
     * that was only made, never pushed to, keeps a push date at or before its creation date.
     */
    boolean recentlyWorkedOn(OffsetDateTime cutoff) {
        return !archived && pushedAt != null && createdAt != null
                && pushedAt.isAfter(cutoff) && pushedAt.isAfter(createdAt.plusHours(1));
    }

    /** The forks worth comparing, best first: most stars, then most recent push. */
    static List<Fork> candidates(List<Fork> forks, OffsetDateTime cutoff) {
        return forks.stream()
                .filter(f -> f.stars >= MIN_STARS && f.recentlyWorkedOn(cutoff))
                .sorted(Comparator.<Fork>comparingInt(Fork::stars).reversed()
                        .thenComparing(Fork::pushedAt, Comparator.reverseOrder()))
                .limit(MAX_COMPARED)
                .toList();
    }

    /** After comparing: drops forks with nothing new (only synced with the original) and keeps the best few. */
    static List<Fork> keep(List<Fork> compared) {
        return compared.stream().filter(f -> f.aheadBy != 0).limit(MAX_SHOWN).toList();
    }

    Fork withAheadBy(int n) {
        return new Fork(fullName, stars, createdAt, pushedAt, archived, defaultBranch, description, n);
    }

    /** e.g. "42 commits ahead · 1.2k stars · pushed 2026-11-30" */
    String note() {
        String ahead = aheadBy < 0 ? "" : aheadBy + (aheadBy == 1 ? " commit" : " commits") + " ahead · ";
        return ahead + stars(stars) + " · pushed " + pushedAt.toLocalDate();
    }

    static String stars(int n) {
        if (n >= 1000) {
            String k = String.format(java.util.Locale.ROOT, "%.1f", n / 1000.0);
            return (k.endsWith(".0") ? k.substring(0, k.length() - 2) : k) + "k stars";
        }
        return n + (n == 1 ? " star" : " stars");
    }
}
