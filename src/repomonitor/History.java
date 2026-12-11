package repomonitor;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

/**
 * Past runs, one small JSON file each, so a run can say what changed since the last time a repo was
 * checked. Only the newest KEEP runs are kept.
 */
final class History {

    static final int KEEP = 30;
    private static final DateTimeFormatter FILE_TIME = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'");

    /** How a repo's status moved compared with the last time it was checked. */
    enum Change {
        NONE(""), FIRST_CHECK("New"), NEWLY_STALE("Newly stale"), RECOVERED("Recovered"), NEW_ERROR("New error");

        final String label;

        Change(String label) {
            this.label = label;
        }
    }

    /** One repo in one run. status is "active", "stale" or "error". Dates are yyyy-mm-dd. */
    record Entry(String repo, String status, boolean archived, String lastUpkeep, String from,
                 String description, String verdict, String error, String detail,
                 String fork, String forkNote,   // best active fork ("" if none), e.g. "12 commits ahead · 40 stars"
                 String warnings) {   // its packages' deprecation and vulnerability warnings, "" if none
        boolean stale() { return "stale".equals(status); }
        boolean failed() { return "error".equals(status); }

        /** Whole days from lastUpkeep to today, or -1 when unknown. */
        long daysAgo() {
            try {
                return ChronoUnit.DAYS.between(LocalDate.parse(lastUpkeep), LocalDate.now(ZoneOffset.UTC));
            } catch (RuntimeException e) {
                return -1;
            }
        }
    }

    record Run(OffsetDateTime checkedAt, int months, List<Entry> entries) {
        Entry find(String repo) {
            for (Entry e : entries) {
                if (e.repo().equalsIgnoreCase(repo)) return e;
            }
            return null;
        }
    }

    /** One point in a repo's timeline. */
    record Point(OffsetDateTime at, Entry entry) {}

    private final Path dir;

    History(Path dir) {
        this.dir = dir;
    }

    Path dir() {
        return dir;
    }

    /** The default place for the desktop app: a folder in the user's home directory. */
    static History forUser() {
        return new History(Path.of(System.getProperty("user.home"), ".repo-health-monitor", "history"));
    }

    // ---------- reading and writing ----------

    /** All saved runs, newest first. Files that cannot be read are skipped. */
    List<Run> load() {
        List<Run> runs = new ArrayList<>();
        if (!Files.isDirectory(dir)) return runs;
        try (Stream<Path> files = Files.list(dir)) {
            List<Path> sorted = files
                    .filter(p -> p.getFileName().toString().matches("run-.*\\.json"))
                    .sorted((a, b) -> b.getFileName().toString().compareTo(a.getFileName().toString()))
                    .toList();
            for (Path p : sorted) {
                try {
                    runs.add(parse(Files.readString(p, StandardCharsets.UTF_8)));
                } catch (IOException | RuntimeException ignored) {
                    // a damaged or half-written file: skip it rather than lose the rest
                }
            }
        } catch (IOException ignored) {
            // folder unreadable: behave as if there is no history
        }
        return runs;
    }

    /** Saves a run and deletes the oldest files beyond KEEP. */
    void save(Run run) throws IOException {
        Files.createDirectories(dir);
        String base = "run-" + run.checkedAt().withOffsetSameInstant(ZoneOffset.UTC).format(FILE_TIME);
        Path file = dir.resolve(base + ".json");
        for (int n = 2; Files.exists(file); n++) file = dir.resolve(base + "-" + n + ".json");
        Path tmp = dir.resolve(file.getFileName() + ".tmp");
        Files.writeString(tmp, toJson(run), StandardCharsets.UTF_8);
        Files.move(tmp, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        prune();
    }

    /** Deletes every saved run. */
    void clear() throws IOException {
        if (!Files.isDirectory(dir)) return;
        try (Stream<Path> files = Files.list(dir)) {
            for (Path p : files.filter(p -> p.getFileName().toString().startsWith("run-")).toList()) {
                Files.deleteIfExists(p);
            }
        }
    }

    private void prune() throws IOException {
        try (Stream<Path> files = Files.list(dir)) {
            List<Path> runs = files
                    .filter(p -> p.getFileName().toString().matches("run-.*\\.json"))
                    .sorted((a, b) -> b.getFileName().toString().compareTo(a.getFileName().toString()))
                    .toList();
            for (Path old : runs.subList(Math.min(KEEP, runs.size()), runs.size())) Files.deleteIfExists(old);
        }
    }

    // ---------- turning results into history ----------

    static Run runOf(Checker.Report report, int months, OffsetDateTime at) {
        List<Entry> entries = new ArrayList<>();
        for (Checker.Result r : report.results()) entries.add(entryOf(r));
        return new Run(at, months, entries);
    }

    static Entry entryOf(Checker.Result r) {
        RepoHealth h = r.health();
        if (h == null) {
            return new Entry(r.repo(), "error", false, "", "", "", "", r.error(),
                    "Could not check " + r.repo() + ":\n" + r.error(), "", "", "");
        }
        RepoHealth.Signal last = h.lastActivity();
        String detail = r.summary() == null ? h.toReport()
                : "AI assessment\n" + r.summary() + "\n\n" + h.toReport();
        Fork best = h.activeForks() == null || h.activeForks().isEmpty() ? null : h.activeForks().get(0);
        return new Entry(r.repo(), h.stale() ? "stale" : "active", h.archived(),
                last.at().toLocalDate().toString(), last.kind(), h.description(),
                r.verdict() == null ? "" : r.verdict(), "", detail,
                best == null ? "" : best.fullName(), best == null ? "" : best.note(), "");
    }

    // ---------- comparing ----------

    /**
     * The runs made with the same stale window. A run with another window is no basis for "what
     * changed": a repo idle for 8 months is stale at 6 months and active at 12, though nothing happened.
     */
    static List<Run> sameWindow(List<Run> runs, int months) {
        return runs.stream().filter(r -> r.months() == months).toList();
    }

    /**
     * Compares a repo's entry now with the runs before it (newest first). An error is compared with
     * the last result of any kind; stale/active is compared with the last result that was not an error,
     * so a one-off network failure in between does not hide or invent a change.
     */
    static Change change(Entry now, List<Run> earlier) {
        Entry before = null;
        Entry lastOk = null;
        for (Run run : earlier) {
            Entry e = run.find(now.repo());
            if (e == null) continue;
            if (before == null) before = e;
            if (lastOk == null && !e.failed()) lastOk = e;
            if (lastOk != null) break;
        }
        if (before == null) return Change.FIRST_CHECK;
        if (now.failed()) return before.failed() ? Change.NONE : Change.NEW_ERROR;
        if (now.stale()) return lastOk == null || !lastOk.stale() ? Change.NEWLY_STALE : Change.NONE;
        return lastOk != null && lastOk.stale() ? Change.RECOVERED : Change.NONE;
    }

    /** True for changes worth an alert: something got worse, or a first check found a problem. */
    static boolean worse(Change c, Entry now) {
        return c == Change.NEWLY_STALE || c == Change.NEW_ERROR
                || c == Change.FIRST_CHECK && (now.stale() || now.failed());
    }

    /** The repo's results across runs, newest first. */
    static List<Point> timeline(String repo, List<Run> runs) {
        List<Point> out = new ArrayList<>();
        for (Run run : runs) {
            Entry e = run.find(repo);
            if (e != null) out.add(new Point(run.checkedAt(), e));
        }
        return out;
    }

    // ---------- JSON ----------

    private static String toJson(Run run) {
        StringBuilder sb = new StringBuilder();
        sb.append("{\n  \"checkedAt\": ").append(Json.quote(run.checkedAt().toString()))
          .append(",\n  \"months\": ").append(run.months())
          .append(",\n  \"entries\": [");
        for (int i = 0; i < run.entries().size(); i++) {
            Entry e = run.entries().get(i);
            sb.append(i == 0 ? "\n" : ",\n").append("    {")
              .append("\"repo\": ").append(Json.quote(e.repo()))
              .append(", \"status\": ").append(Json.quote(e.status()))
              .append(", \"archived\": ").append(e.archived())
              .append(", \"lastUpkeep\": ").append(Json.quote(e.lastUpkeep()))
              .append(", \"from\": ").append(Json.quote(e.from()))
              .append(", \"description\": ").append(Json.quote(e.description()))
              .append(", \"verdict\": ").append(Json.quote(e.verdict()))
              .append(", \"error\": ").append(Json.quote(e.error()))
              .append(", \"detail\": ").append(Json.quote(e.detail()))
              .append(", \"fork\": ").append(Json.quote(e.fork()))
              .append(", \"forkNote\": ").append(Json.quote(e.forkNote()))
              .append(", \"warnings\": ").append(Json.quote(e.warnings()))
              .append('}');
        }
        return sb.append("\n  ]\n}\n").toString();
    }

    private static Run parse(String text) {
        Object root = Json.parse(text);
        List<Entry> entries = new ArrayList<>();
        if (Json.at(root, "entries") instanceof List<?> list) {
            for (Object o : list) {
                entries.add(new Entry(Json.str(o, "repo"), Json.str(o, "status"), Json.bool(o, "archived"),
                        Json.str(o, "lastUpkeep"), Json.str(o, "from"), Json.str(o, "description"),
                        Json.str(o, "verdict"), Json.str(o, "error"), Json.str(o, "detail"),
                        Json.str(o, "fork"), Json.str(o, "forkNote"),   // "" in files saved before forks
                        Json.str(o, "warnings")));   // "" in files saved before warnings
            }
        }
        return new Run(OffsetDateTime.parse(Json.str(root, "checkedAt")), Json.integer(root, "months"), entries);
    }
}
