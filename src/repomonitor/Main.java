package repomonitor;

import java.nio.file.Path;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Command-line version (no JavaFX needed at runtime), handy for a scheduled GitHub Action.
 *
 *   ./gradlew check-repos --args="owner/repo my-org/* --months 6 [--no-ai]"
 *
 * Reads the token from the GITHUB_TOKEN environment variable.
 * Exit code: 0 = all good, 1 = something to look at (see --fail-on), 2 = bad usage.
 */
public class Main {

    private static final String USAGE = """
            Usage: repomonitor.Main <target>... [options]

            Targets:
              owner/name          one repository (a github.com URL works too)
              owner/*             every repository of a user or organization
                                  (quote it in a shell: 'my-org/*')

            Options:
              --months N          stale if no upkeep by a person in N months (1-120, default 6)
              --no-ai             skip Claude's assessment of stale repos
              --no-fork-search    don't look for active forks of stale repos
              --include-forks     with owner/*, also check forks
              --include-archived  with owner/*, also check archived repos
              --deps FILE         also check the GitHub repos behind a build file's dependencies
                                  (package.json, requirements*.txt, pyproject.toml, Pipfile, pom.xml,
                                  build.gradle(.kts), libs.versions.toml, go.mod, Cargo.toml, Gemfile, composer.json,
                                  *.csproj/.fsproj/.vbproj, packages.config, pubspec.yaml)
              --npm FILE          same as --deps
              --format F          text (default) or markdown, for a CI summary or pull request comment
              --max N             check at most N repos per run (default %d)
              --history DIR       save this run in DIR and report what changed since earlier runs
                                  (keeps the last %d runs)
              --fail-on any       exit 1 if any repo is stale or could not be checked (default)
              --fail-on changes   exit 1 only if a repo became stale, newly failed, or is new and
                                  stale or failing, or a registry lookup failed (needs --history)
              --fail-on new       exit 1 only if a dependency added since --deps-baseline comes from a
                                  stale or failing repo (without a baseline, same as any)
              --deps-baseline F   an earlier version of the --deps file, e.g. from the base branch;
                                  dependencies not in it are marked new
              --help              show this message

            Needs a GitHub token in the GITHUB_TOKEN environment variable. Claude's assessment needs an
            Anthropic sign-in (`ant auth login`) or an ANTHROPIC_API_KEY environment variable.
            Exit code: 0 = all good, 1 = something to look at (see --fail-on), 2 = bad usage."""
            .formatted(Checker.DEFAULT_MAX, History.KEEP);

    public static void main(String[] args) {
        Set<String> targets = new LinkedHashSet<>();   // keeps order, drops duplicates
        int months = 6;
        int max = Checker.DEFAULT_MAX;
        boolean useAi = true;
        boolean findForks = true;
        boolean forks = false;
        boolean archived = false;
        Path historyDir = null;
        String failOn = "any";
        Path depsFile = null;
        Path baselineFile = null;
        boolean markdown = false;
        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--help", "-h" -> {
                    System.out.println(USAGE);
                    System.exit(0);
                }
                case "--months" -> {
                    if (i + 1 >= args.length) usageError("--months needs a number.");
                    months = parseNumber("--months", args[++i], 1, 120);
                }
                case "--max" -> {
                    if (i + 1 >= args.length) usageError("--max needs a number.");
                    max = parseNumber("--max", args[++i], 1, 10_000);
                }
                case "--history" -> {
                    if (i + 1 >= args.length) usageError("--history needs a folder.");
                    historyDir = Path.of(args[++i]);
                }
                case "--fail-on" -> {
                    if (i + 1 >= args.length) usageError("--fail-on needs \"any\", \"changes\" or \"new\".");
                    failOn = args[++i];
                    if (!List.of("any", "changes", "new").contains(failOn)) {
                        usageError("--fail-on must be \"any\", \"changes\" or \"new\", not \"" + failOn + "\".");
                    }
                }
                case "--deps-baseline" -> {
                    if (i + 1 >= args.length) usageError("--deps-baseline needs a build file.");
                    baselineFile = Path.of(args[++i]);
                }
                case "--deps", "--npm" -> {
                    if (i + 1 >= args.length) usageError(args[i] + " needs a build file, such as package.json or pom.xml.");
                    if (depsFile != null) usageError("Give only one dependency file.");
                    depsFile = Path.of(args[++i]);
                }
                case "--format" -> {
                    if (i + 1 >= args.length) usageError("--format needs \"text\" or \"markdown\".");
                    String f = args[++i];
                    if (!f.equals("text") && !f.equals("markdown")) {
                        usageError("--format must be \"text\" or \"markdown\", not \"" + f + "\".");
                    }
                    markdown = f.equals("markdown");
                }
                case "--no-ai" -> useAi = false;
                case "--no-fork-search" -> findForks = false;
                case "--include-forks" -> forks = true;
                case "--include-archived" -> archived = true;
                default -> {
                    if (args[i].startsWith("--")) usageError("Unknown option " + args[i] + ".");
                    try {
                        targets.add(GitHubClient.normalizeTarget(args[i]));
                    } catch (IllegalArgumentException e) {
                        usageError(e.getMessage() + ".");
                    }
                }
            }
        }
        if (baselineFile != null && depsFile == null) usageError("--deps-baseline needs --deps FILE.");
        if (markdown) {   // the report has emoji; Windows consoles otherwise print them as "?"
            System.setOut(new java.io.PrintStream(new java.io.FileOutputStream(java.io.FileDescriptor.out), true,
                    java.nio.charset.StandardCharsets.UTF_8));
        }
        Dependencies.Mapping npm = null;   // the dependency file's mapping, for labels
        Set<String> newNames = null;       // dependencies added since --deps-baseline, null without one
        if (depsFile != null) {
            npm = loadDeps(depsFile, !targets.isEmpty() || markdown, markdown);
            targets.addAll(npm.repos().keySet());
            if (baselineFile != null) newNames = newSince(depsFile, baselineFile);
            if (targets.isEmpty() && markdown) {   // nothing to check is a result, not an error, in CI
                System.out.print(markdown(depsFile.toString(), new Checker.Report(List.of(), 0, null), months, npm, newNames));
                System.exit(!failOn.equals("changes") && failsWithoutHistory(failOn, new Checker.Report(List.of(), 0, null),
                        npm, newNames) ? 1 : 0);   // e.g. the registry was down for every dependency
            }
        }
        if (targets.isEmpty()) usageError("Give at least one repo (owner/name) or owner/*.");
        boolean failOnChanges = failOn.equals("changes");
        if (failOnChanges && historyDir == null) usageError("--fail-on changes needs --history DIR.");

        String token = System.getenv("GITHUB_TOKEN");
        if (token == null || token.isBlank()) {
            System.err.println("Set the GITHUB_TOKEN environment variable first.");
            System.exit(2);
        }

        // null: the SDK reads ANTHROPIC_API_KEY or an `ant auth login` sign-in by itself.
        Checker checker = new Checker(token.strip(), null, months, useAi, findForks, forks, archived, max);
        Checker.Report report;
        try {
            // Progress goes to stderr so stdout stays a clean report.
            report = checker.run(new ArrayList<>(targets), new Checker.Listener() {
                @Override public void message(String text) { System.err.println(text); }
                @Override public void started(int total) { System.err.println("Checking " + total + " repositories..."); }
                @Override public void checked(Checker.Result r, int done, int total) {
                    if (done % 10 == 0 || done == total) System.err.println("  " + done + " of " + total + " checked");
                }
                @Override public void askingModel(String repo) { System.err.println("  asking Claude about " + repo); }
            });
        } catch (InterruptedException e) {
            System.exit(130);
            return;
        }
        History.Run run = History.runOf(report, months, OffsetDateTime.now(ZoneOffset.UTC));
        Map<String, History.Change> changes = new LinkedHashMap<>();
        boolean worse = false;
        List<History.Run> earlier = List.of();
        if (historyDir != null) {
            History history = new History(historyDir);
            earlier = History.sameWindow(history.load(), months);
            for (History.Entry e : run.entries()) {
                History.Change c = History.change(e, earlier);
                changes.put(e.repo(), c);
                worse |= History.worse(c, e);
            }
            if (!markdown) printChanges(run, changes, earlier);
            try {
                history.save(run);
            } catch (java.io.IOException e) {
                System.err.println("Could not save history in " + historyDir + ": " + e.getMessage());
            }
        }
        if (markdown) {
            System.out.print(markdown(depsFile == null ? String.join(", ", targets) : depsFile.toString(),
                    report, months, npm, newNames, historyDir == null ? null : changes,
                    earlier.isEmpty() ? null : earlier.get(0).checkedAt().toLocalDate()));
        } else {
            print(report, months, changes, npm);
        }
        boolean problem = failOnChanges ? failsOnChanges(worse, npm) : failsWithoutHistory(failOn, report, npm, newNames);
        System.exit(problem ? 1 : 0);
    }

    /**
     * Reads and maps a build file, printing what was found. Exits 2 if the file can't be read, or if nothing
     * could be mapped and no other targets were given.
     */
    private static Dependencies.Mapping loadDeps(Path file, boolean otherTargets, boolean markdown) {
        java.io.PrintStream out = markdown ? System.err : System.out;   // markdown: stdout is only the report
        Dependencies.Parsed parsed;
        try {
            parsed = Dependencies.read(file);
        } catch (java.io.IOException | IllegalArgumentException e) {
            String why = e instanceof java.nio.file.NoSuchFileException ? "no such file" : e.getMessage();
            usageError("Could not read " + file + ": " + why);
            return null;
        }
        List<Dependencies.Dependency> deps = parsed.deps();
        String eco = parsed.ecosystem();
        if (deps.isEmpty() && parsed.unread().isEmpty()) {
            out.println(eco + ": no dependencies found in " + file + ".");
            out.println();
            return new Dependencies.Mapping(Map.of(), List.of());
        }
        if (!deps.isEmpty()) System.err.println("Looking up " + deps.size() + " " + eco + " " + Dependencies.noun(eco, deps.size()) + "...");
        try {
            Dependencies.Mapping m = Dependencies.lookUp(parsed);
            out.println(depsSummary(eco, m));
            if (m.repos().isEmpty() && m.packageCount() > 0 && !otherTargets) {
                usageError("None of the " + eco + " " + Dependencies.noun(eco, 2) + " could be mapped to a GitHub repo.");
            }
            return m;
        } catch (InterruptedException e) {
            System.exit(130);
            return null;
        }
    }

    /**
     * What depsFile adds compared with baseline (an earlier version of it). An unreadable baseline counts
     * everything as new, with a warning.
     */
    private static Set<String> newSince(Path depsFile, Path baseline) {
        try {
            Dependencies.Parsed now = Dependencies.read(depsFile);
            try {
                return Dependencies.newNames(now, Dependencies.read(baseline));
            } catch (java.io.IOException | IllegalArgumentException e) {
                System.err.println("Could not read the baseline " + baseline + " (" + e.getMessage()
                        + "); every dependency counts as new.");
                return Dependencies.newNames(now, new Dependencies.Parsed(now.ecosystem(), List.of(), List.of()));
            }
        } catch (java.io.IOException | IllegalArgumentException e) {
            return null;   // not reached: loadDeps already read depsFile
        }
    }

    /** --fail-on any or new (new needs a baseline, else it acts like any). */
    private static boolean failsWithoutHistory(String failOn, Checker.Report report, Dependencies.Mapping deps,
                                               Set<String> newNames) {
        return failOn.equals("new") && newNames != null ? failsOnNew(report, deps, newNames) : failsOnAny(report, deps);
    }

    /** --fail-on changes: something got worse since the last run, or a registry could not be asked (an outage). */
    static boolean failsOnChanges(boolean worse, Dependencies.Mapping deps) {
        return worse || deps != null && deps.unmapped().stream().anyMatch(Dependencies::lookupFailed);
    }

    /** --fail-on any: a repo is stale or could not be checked. */
    static boolean failsOnAny(Checker.Report report, Dependencies.Mapping deps) {
        return report.stale() > 0 || report.errors() > 0
               || deps != null && deps.unmapped().stream().anyMatch(Dependencies::lookupFailed);
    }

    /** --fail-on new: a dependency added since the baseline comes from a stale or unreachable repo. */
    static boolean failsOnNew(Checker.Report report, Dependencies.Mapping deps, Set<String> newNames) {
        return newLookupFailures(deps, newNames) > 0 || report.results().stream()
                .filter(r -> r.stale() || r.health() == null)
                .anyMatch(r -> deps.repos().getOrDefault(r.repo(), List.of()).stream()
                        .anyMatch(d -> newNames.contains(d.name())));
    }

    /** "npm: 42 packages, 38 mapped to 35 repos, 4 not mapped:" and one line per unmapped dependency. */
    static String depsSummary(String ecosystem, Dependencies.Mapping m) {
        int total = m.packageCount();
        int mapped = total - m.unmapped().size();
        int repos = m.repos().size();
        StringBuilder sb = new StringBuilder(ecosystem + ": " + total + " " + Dependencies.noun(ecosystem, total) + ", "
                + mapped + " mapped to " + repos + (repos == 1 ? " repo" : " repos"));
        LockFiles.Lock lock = m.lock();
        if (lock != null && lock.note() == null) {
            int more = lock.transitive().size();
            sb.append(" (versions from ").append(lock.file()).append(", ").append(more)
              .append(more == 1 ? " more package in it)" : " more packages in it)");
        }
        String note = (lock != null && lock.note() != null ? lock.note() + "\n" : "")
                + (m.vulnerabilityNote() == null ? "" : m.vulnerabilityNote() + "\n");
        if (m.unmapped().isEmpty()) return sb.append(".\n").append(note).toString();
        sb.append(", ").append(m.unmapped().size()).append(" not mapped:\n");
        for (Dependencies.Unmapped u : m.unmapped()) {
            List<String> warnings = m.warnings(u.dependency());
            sb.append("  ").append(u.dependency().name()).append(u.dependency().dev() ? " (dev)" : "")
                    .append("  ").append(u.reason())
                    .append(warnings.isEmpty() ? "" : "  (" + String.join("; ", warnings) + ")").append('\n');
        }
        return sb.append(note).toString();
    }

    static final String TRANSITIVE_TITLE = "Vulnerable packages pulled in by your dependencies";

    /**
     * One line per vulnerable package the dependencies pull in; or the one "No known vulnerabilities ..." line; or
     * nothing when no lock file was read or the check failed.
     */
    static List<String> transitiveLines(Dependencies.Mapping m) {
        LockFiles.Lock lock = m.lock();
        if (lock == null || lock.note() != null || m.vulnerabilityNote() != null || lock.transitive().isEmpty()) return List.of();
        if (m.transitive().isEmpty()) {
            return List.of("No known vulnerabilities in the " + lock.transitive().size() + " packages your dependencies pull in.");
        }
        return m.transitive().stream().map(v -> pulledIn(v.pkg()) + ": " + count(v.ids()) + ": " + String.join(", ", v.ids())).toList();
    }

    /** "qs 6.5.2 (via express)", "x 1.0 (via a, b, c and 2 more) (dev)" or "x 1.0 (pulled in by a dependency)". */
    private static String pulledIn(LockFiles.Locked p) {
        List<String> via = p.via();
        String who = via.isEmpty() ? "pulled in by a dependency"
                : "via " + String.join(", ", via.subList(0, Math.min(3, via.size()))) + (via.size() > 3 ? " and " + (via.size() - 3) + " more" : "");
        return p.name() + " " + p.version() + " (" + who + ")" + (p.dev() ? " (dev)" : "");
    }

    private static String count(List<String> ids) {
        return ids.size() + (ids.size() == 1 ? " known vulnerability" : " known vulnerabilities");
    }

    /** "        warning: ..." for a repo whose packages have warnings, "" otherwise. */
    static String warningLine(Dependencies.Mapping deps, String repo) {
        String w = deps == null ? "" : deps.warningsFor(repo);
        return w.isEmpty() ? "" : "        warning: " + w;
    }

    /** "  (express)" after a repo that came from --deps, "" otherwise. */
    private static String packages(Dependencies.Mapping npm, String repo) {
        String label = npm == null ? "" : npm.label(repo);
        return label.isEmpty() ? "" : "  (" + label + ")";
    }

    /** "Changes since the last run" section, printed first so it is what people read. */
    private static void printChanges(History.Run run, Map<String, History.Change> changes, List<History.Run> earlier) {
        System.out.println(earlier.isEmpty() ? "No earlier runs saved with --months " + run.months() + ": this run is the baseline."
                : "Changes since earlier runs (last one " + earlier.get(0).checkedAt().toLocalDate() + "):");
        if (earlier.isEmpty()) {
            System.out.println();
            return;
        }
        int shown = 0;
        for (History.Entry e : run.entries()) {
            History.Change c = changes.get(e.repo());
            if (c == History.Change.NONE || c == History.Change.FIRST_CHECK && !e.stale() && !e.failed()) continue;
            String what = switch (c) {
                case FIRST_CHECK -> "NEW (" + e.status() + ")";
                case NEWLY_STALE -> "NEWLY STALE";
                case RECOVERED -> "RECOVERED";
                case NEW_ERROR -> "NEW ERROR";
                case NONE -> "";
            };
            System.out.printf("  %-14s %s%s%n", what, e.repo(), e.failed() ? "  " + e.error() : "");
            shown++;
        }
        if (shown == 0) System.out.println("  nothing changed");
        System.out.println();
    }

    /**
     * The report as GitHub Markdown, for a CI run summary or pull request comment. deps may be null (no
     * --deps). newNames: dependencies added since --deps-baseline, or null without a baseline.
     */
    static String markdown(String file, Checker.Report report, int months, Dependencies.Mapping deps,
                           Set<String> newNames) {
        return markdown(file, report, months, deps, newNames, null, null);
    }

    /**
     * As above, with what changed since the last run: changes is null without --history; lastRun is the date of the
     * last earlier run, null on the first run with history.
     */
    static String markdown(String file, Checker.Report report, int months, Dependencies.Mapping deps,
                           Set<String> newNames, Map<String, History.Change> changes, java.time.LocalDate lastRun) {
        Dependencies.Mapping m = deps == null ? new Dependencies.Mapping(Map.of(), List.of()) : deps;
        StringBuilder md = new StringBuilder("## Dependency health: `" + file + "`\n\n");
        List<Checker.Result> results = new ArrayList<>(report.results());
        long lookupErrors = m.unmapped().stream().filter(Dependencies::lookupFailed).count();
        if (lookupErrors > 0) {
            md.append("**").append(lookupErrors).append(lookupErrors == 1 ? " dependency" : " dependencies")
                    .append(" could not be looked up** (registry error, listed below), so ")
                    .append(lookupErrors == 1 ? "its repo was" : "their repos were").append(" not checked.\n\n");
        }
        if (m.lock() != null && m.lock().note() != null) md.append(cell(m.lock().note())).append(".\n\n");
        if (m.vulnerabilityNote() != null) {
            md.append(Character.toUpperCase(m.vulnerabilityNote().charAt(0))).append(cell(m.vulnerabilityNote().substring(1)))
                    .append(".\n\n");
        }
        if (results.isEmpty()) {
            md.append("No dependencies with a GitHub repository to check.\n");
        } else {
            if (newNames != null) {
                long added = newLookupFailures(m, newNames) + results.stream().filter(r -> r.stale() || r.health() == null)
                        .flatMap(r -> m.repos().getOrDefault(r.repo(), List.of()).stream())
                        .filter(d -> newNames.contains(d.name())).count();
                md.append(added == 0 ? "No dependency added in this change comes from a stale or unreachable repo.\n\n"
                        : "**" + added + (added == 1 ? " dependency added in this change comes"
                                                     : " dependencies added in this change come")
                          + " from a stale or unreachable repo.**\n\n");
            }
            long stale = report.stale();
            long errors = report.errors();
            md.append(stale).append(" of ").append(results.size()).append(" repos look unmaintained (no upkeep by a person in ")
                    .append(months).append("+ months)")
                    .append(errors > 0 ? ", " + errors + " could not be checked.\n\n" : ".\n\n");
            if (changes != null) md.append(changesSection(results, m, changes, lastRun, months));
            results.sort(java.util.Comparator.comparingInt(r -> rank(r, m, newNames)));   // stable: keeps check order
            md.append("| Status | Repository | Dependency | Last upkeep | Warnings | Note |\n|---|---|---|---|---|---|\n");
            for (Checker.Result r : results) {
                RepoHealth h = r.health();
                String status = h == null ? "⚠️ Error" : r.stale() ? "🔴 Stale" : "🟢 Active";
                if (h != null && h.archived()) status += " (archived)";
                String names = String.join(", ", m.repos().getOrDefault(r.repo(), List.of()).stream()
                        .map(d -> cell(d.name()) + (d.dev() ? " (dev)" : "")
                                  + (newNames != null && newNames.contains(d.name()) ? " **(new)**" : ""))
                        .toList());
                String upkeep = h == null ? "" : h.lastActivity().at().toLocalDate() + " (" + h.daysSinceActivity() + (h.daysSinceActivity() == 1 ? " day)" : " days)");
                List<String> note = new ArrayList<>();
                if (h == null) note.add(cell(r.error()));
                if (r.verdict() != null) note.add("AI: " + cell(r.verdict()));
                if (h != null && h.activeForks() != null && !h.activeForks().isEmpty()) {
                    String fork = h.activeForks().get(0).fullName();
                    note.add("fork: [" + fork + "](https://github.com/" + fork + ")");
                }
                md.append("| ").append(status).append(" | [").append(r.repo()).append("](https://github.com/")
                        .append(r.repo()).append(") | ").append(names).append(" | ").append(upkeep).append(" | ")
                        .append(mdWarnings(m, m.repos().getOrDefault(r.repo(), List.of()))).append(" | ")
                        .append(String.join(" · ", note)).append(" |\n");
            }
            if (report.notChecked() > 0) {
                md.append("\n").append(report.notChecked()).append(" more repos were not checked because of --max.\n");
            }
            if (report.claudeProblem() != null) {
                md.append("\nClaude was skipped after the first failure: ").append(cell(report.claudeProblem())).append(".\n");
            }
        }
        if (!m.transitive().isEmpty() && !transitiveLines(m).isEmpty()) {
            md.append("\n### ").append(TRANSITIVE_TITLE).append("\n\n");
            int shown = Math.min(50, m.transitive().size());
            for (Dependencies.Vulnerable v : m.transitive().subList(0, shown)) {
                // in a code span: a scoped name such as @babel/core must not mention anyone
                md.append("- `").append(pulledIn(v.pkg()).replace('`', '\'')).append("`: ").append(count(v.ids())).append(": ")
                  .append(String.join(", ", v.ids().stream().map(Main::osvLink).toList())).append('\n');
            }
            if (m.transitive().size() > shown) md.append("- and ").append(m.transitive().size() - shown).append(" more\n");
        } else {
            for (String line : transitiveLines(m)) md.append('\n').append(line).append('\n');
        }
        if (!m.unmapped().isEmpty()) {
            int n = m.unmapped().size();
            md.append("\n<details><summary>").append(n).append(n == 1 ? " dependency" : " dependencies")
                    .append(" not checked</summary>\n\n");
            for (Dependencies.Unmapped u : m.unmapped()) {
                md.append("- `").append(u.dependency().name().replace("`", "'")).append("`")
                        .append(u.dependency().dev() ? " (dev)" : "").append(": ").append(cell(u.reason()));
                List<String> warnings = m.warnings(u.dependency());
                if (!warnings.isEmpty()) md.append(" (").append(String.join("; ", warnings.stream().map(Main::mdWarning).toList())).append(')');
                md.append('\n');
            }
            md.append("\n</details>\n");
        }
        md.append("\n<sub>Checked by [Repo Health Monitor](https://github.com/ElliottRutherford/RepoMonitor). ")
                .append("Stale: no commit, release, merged PR or maintainer reply by a person in ").append(months)
                .append(" months.</sub>\n");
        return md.toString();
    }

    private static final java.util.regex.Pattern VULNERABILITIES = java.util.regex.Pattern.compile(
            "(\\d+ (?:known )?vulnerabilit(?:y|ies) (?:in pinned|in locked|unfixed in the newest release) \\S+: )(.+)");

    /** The warnings of a repo's packages for a table cell, one per line, each named when the repo has several. */
    private static String mdWarnings(Dependencies.Mapping m, List<Dependencies.Dependency> deps) {
        List<String> lines = new ArrayList<>();
        for (Dependencies.Dependency d : deps) {
            for (String w : m.warnings(d)) lines.add((deps.size() > 1 ? cell(d.name()) + ": " : "") + mdWarning(w));
        }
        return String.join("<br>", lines);
    }

    /** One warning as Markdown, each vulnerability ID linked to its OSV.dev page. */
    private static String mdWarning(String warning) {
        java.util.regex.Matcher v = VULNERABILITIES.matcher(warning);
        // registry text in a code span: an @name, #123 or image link in it must not ping, link or load anything
        if (!v.matches()) return "`" + warning.replace('`', '\'').replace("|", "\\|").replaceAll("\\s*\\R\\s*", " ").strip() + "`";
        return cell(v.group(1)) + " " + String.join(", ", java.util.Arrays.stream(v.group(2).split(", ")).map(Main::osvLink).toList());
    }

    private static String osvLink(String id) {
        String safe = id.replaceAll("[^A-Za-z0-9._:-]", "");
        return "[" + safe + "](https://osv.dev/vulnerability/" + safe + ")";
    }

    /** "### What changed since the last run": newly stale, new errors, recovered, each with its dependencies. */
    private static String changesSection(List<Checker.Result> results, Dependencies.Mapping m,
                                         Map<String, History.Change> changes, java.time.LocalDate lastRun, int months) {
        if (lastRun == null) {   // also when the history only has runs with another --months: those don't compare
            return "No earlier run with months = " + months + " in the saved history: changes since this run will show "
                   + "from the next one.\n\n";
        }
        StringBuilder sb = new StringBuilder();
        // newly checked repos count too when they are stale or failing: they fail --fail-on changes
        for (String kind : List.of("newly stale", "new error", "new stale", "new failing", "recovered")) {
            for (Checker.Result r : results) {
                History.Change c = changes.get(r.repo());
                boolean failing = r.health() == null;
                String label = switch (kind) {
                    case "newly stale" -> c == History.Change.NEWLY_STALE ? "🔴 Newly stale" : null;
                    case "new error" -> c == History.Change.NEW_ERROR ? "⚠️ New error" : null;
                    case "new stale" -> c == History.Change.FIRST_CHECK && !failing && r.stale() ? "🔴 New, stale" : null;
                    case "new failing" -> c == History.Change.FIRST_CHECK && failing ? "⚠️ New, error" : null;
                    default -> c == History.Change.RECOVERED ? "🟢 Recovered" : null;
                };
                if (label == null) continue;
                List<String> names = m.repos().getOrDefault(r.repo(), List.of()).stream().map(d -> cell(d.name())).toList();
                sb.append("- ").append(label).append(": [").append(r.repo())
                        .append("](https://github.com/").append(r.repo()).append(")")
                        .append(names.isEmpty() ? "" : " (" + String.join(", ", names) + ")").append('\n');
            }
        }
        if (sb.isEmpty()) return "No changes since the last run (" + lastRun + ").\n\n";
        return "### What changed since the last run (" + lastRun + ")\n\n" + sb + "\n";
    }

    /** Dependencies added since the baseline whose registry could not be asked. */
    private static long newLookupFailures(Dependencies.Mapping deps, Set<String> newNames) {
        return deps.unmapped().stream()
                .filter(u -> Dependencies.lookupFailed(u) && newNames.contains(u.dependency().name())).count();
    }

    /** Table order: new problems, then stale, then unreachable, then active. */
    private static int rank(Checker.Result r, Dependencies.Mapping m, Set<String> newNames) {
        boolean problem = r.stale() || r.health() == null;
        boolean added = newNames != null && m.repos().getOrDefault(r.repo(), List.of()).stream()
                .anyMatch(d -> newNames.contains(d.name()));
        if (problem && added) return 0;
        return r.stale() ? 1 : r.health() == null ? 2 : 3;
    }

    /** Text that is safe inside one Markdown table cell. */
    private static String cell(String text) {
        // "<" too: third-party text (API errors, AI verdicts) must not open <!-- or <details> in the comment
        return text == null ? "" : text.replace("|", "\\|").replace("<", "&lt;").replaceAll("\\s*\\R\\s*", " ").strip();
    }

    /** One line per repo, then full details for the stale ones and the errors. */
    private static void print(Checker.Report report, int months, Map<String, History.Change> changes,
                              Dependencies.Mapping npm) {
        List<Checker.Result> results = report.results();
        int width = results.stream().mapToInt(r -> r.repo().length()).max().orElse(10);
        for (Checker.Result r : results) {
            String label;
            String rest;
            if (r.health() == null) {
                label = "ERROR ";
                rest = r.error();
            } else {
                RepoHealth.Signal last = r.health().lastActivity();
                label = r.stale() ? "STALE " : "active";
                rest = "last upkeep " + last.at().toLocalDate() + " (" + r.health().daysSinceActivity()
                        + " days, " + last.kind() + ")" + (r.health().archived() ? " [archived]" : "")
                        + (r.verdict() == null ? "" : "  AI: " + r.verdict())
                        + (r.health().activeForks() == null || r.health().activeForks().isEmpty() ? ""
                           : "  fork: " + r.health().activeForks().get(0).fullName());
            }
            History.Change c = changes.getOrDefault(r.repo(), History.Change.NONE);
            String mark = c == History.Change.NONE || c == History.Change.FIRST_CHECK ? "" : "  [" + c.label + "]";
            System.out.printf("%s  %-" + width + "s  %s%s%s%n", label, r.repo(), rest, mark, packages(npm, r.repo()));
            String warning = warningLine(npm, r.repo());
            if (!warning.isEmpty()) System.out.println(warning);
        }
        List<String> pulled = npm == null ? List.of() : transitiveLines(npm);
        if (!pulled.isEmpty()) {
            System.out.println();
            if (!npm.transitive().isEmpty()) System.out.println(TRANSITIVE_TITLE + ":");
            for (String line : pulled) System.out.println(npm.transitive().isEmpty() ? line : "  " + line);
        }

        for (Checker.Result r : results) {
            if (!r.stale()) continue;
            RepoHealth h = r.health();
            System.out.println();
            System.out.println("=".repeat(60));
            System.out.printf("%s%s  STALE (no upkeep by a person in %d+ months)%s%n",
                    h.fullName(), packages(npm, r.repo()), months, h.archived() ? " [archived]" : "");
            System.out.println("  Signals: " + signalSummary(h));
            System.out.println("  Open issues + PRs: " + h.openIssueCount());
            if (h.activeForks() != null) {
                if (h.activeForks().isEmpty()) System.out.println("  Active forks: none found");
                for (Fork f : h.activeForks()) {
                    System.out.println("  Active fork: https://github.com/" + f.fullName() + "  (" + f.note() + ")");
                }
            }
            if (r.summary() != null) {
                System.out.println("  AI assessment:");
                for (String line : r.summary().split("\n")) System.out.println("    " + line);
            }
        }

        long stale = report.stale();
        long errors = report.errors();
        long checked = results.stream().filter(r -> r.health() != null).count();
        System.out.println();
        System.out.println("=".repeat(60));
        System.out.printf("%d checked: %d stale, %d active, %d error(s).%n",
                checked, stale, checked - stale, errors);
        if (report.notChecked() > 0) {
            System.out.printf("%d more repositories were not checked because of --max; raise it to check them.%n",
                    report.notChecked());
        }
        if (report.claudeProblem() != null) {
            System.out.println("Claude was skipped after the first failure: " + report.claudeProblem() + ".");
        }
    }

    /** e.g. "commit 2026-11-02, release 2026-08-01, merged PR none, maintainer comment 2026-11-20" */
    private static String signalSummary(RepoHealth h) {
        return "commit " + h.lastHumanCommit().map(c -> c.date().toLocalDate().toString()).orElse("none")
                + ", release " + (h.latestRelease() == null ? "none" : h.latestRelease().toLocalDate())
                + ", merged PR " + h.lastMergedPr().map(p -> p.mergedAt().toLocalDate().toString()).orElse("none")
                + ", maintainer comment "
                + h.lastMaintainerComment().map(c -> c.createdAt().toLocalDate().toString()).orElse("none");
    }

    private static int parseNumber(String option, String text, int min, int max) {
        try {
            int n = Integer.parseInt(text.strip());
            if (n >= min && n <= max) return n;
        } catch (NumberFormatException ignored) {
            // fall through to the error below
        }
        usageError(option + " must be a whole number from " + min + " to " + max + ", not \"" + text + "\".");
        return 0;   // not reached
    }

    private static void usageError(String message) {
        System.err.println(message);
        System.err.println();
        System.err.println(USAGE);
        System.exit(2);
    }
}
