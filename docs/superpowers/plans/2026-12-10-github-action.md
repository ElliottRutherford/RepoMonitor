# GitHub Action Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A composite action (`uses: ElliottRutherford/RepoMonitor@v1`) that checks a repo's build-file dependencies in CI, writes a Markdown report to the run summary and a PR comment, and fails on new stale dependencies.

**Architecture:**
- `Main` gains:
  - a pure `markdown(...)` report builder behind `--format markdown`;
  - `--deps-baseline FILE`, which marks the dependencies that are new;
  - `--fail-on new`.
- A composite `action.yml` builds the tool from the action's own checkout and drives the CLI from bash.

**Tech Stack:** Java 21, JUnit 6, GitHub composite actions, `gh api`.

**Spec:** docs/superpowers/specs/2026-12-10-github-action-design.md

## Global Constraints
- In `--format markdown`, stdout holds only the Markdown report. Progress and summaries go to stderr.
- Exit codes: 0 means OK, 1 means a problem by `--fail-on`, 2 means a usage or file error.
- In markdown mode, nothing to check (no dependencies, or none mapped) prints a report and exits 0, without
  needing a token.
- New-ness is decided by dependency name: npm and Maven names compare in lower case, Python names after
  `PythonFiles.normalize`.
- The action never runs the caller's project code. Inputs reach shell only through `env:`, never inline
  `${{ }}` in scripts.
- PR comment marker: `<!-- repo-health-monitor:<deps path> -->`.

## Review Focus
1. A Gradle PR with a version catalog: the base copy of `gradle/libs.versions.toml` must come along, or every catalog dependency looks new. *(Task 3 handles it; Task 2 tests that catalog-resolved names compare equal)*
2. Pipes or newlines in an AI verdict or error message must not break the Markdown table. *(Task 1 test)*
3. A fork PR (read-only token): the comment fails with a warning, and the summary and exit status stay right. *(Task 3, reviewed by reading)*
4. Build file new in the PR (not on base): no baseline is used, and the run behaves like `any`. *(Task 3)*
5. `--fail-on new` with a new dependency that maps to the same repo as an old one: the repo counts as new, because the PR adds a dependency on it. *(Task 2 test)*

---

### Task 1: Markdown report
**Files:** `src/repomonitor/Main.java`, `test/repomonitor/MainTest.java`.
**Interfaces:** `static String markdown(String file, Checker.Report report, int months, Dependencies.Mapping deps, Set<String> newNames)`. `newNames` is null when there is no baseline.
- [ ] Tests:
  - `markdownTableOrderAndCounts`: rows go new problems first, then stale, then errors, then active.
  - The headline counts and the months come from the input.
  - Repos link to github.com, and each row shows its dependency names.
  - The unmapped dependencies go in a `<details>` list.
- [ ] Test `markdownEscapesCells`: `|` and newlines in a verdict or error are escaped.
- [ ] Test `markdownWithNothingToCheck`: no repos gives a "nothing to check" report.
- [ ] Wire up `--format text|markdown`. In markdown mode, `depsSummary` goes to stderr, and the empty cases exit 0 with a report.
- [ ] Commit "Add a Markdown report format".

### Task 2: Baseline and --fail-on new
**Files:** `Main.java`, `Dependencies.java`, `MainTest.java`, `DependenciesTest.java`.
**Interfaces:**
- `static String Dependencies.key(String ecosystem, String name)`.
- `static Set<String> Dependencies.newNames(Parsed current, Parsed baseline)`, which returns the names in `current` (deps and unread) whose key isn't in `baseline`.
- `static boolean Main.failsOnNew(Checker.Report, Dependencies.Mapping, Set<String> newNames)`.
- [ ] Tests:
  - `newNamesComparesByKey`: Python normalization, Maven case, and unread entries count.
  - `failsOnNewOnlyForNewProblemRepos`, including a new dependency on an existing repo.
- [ ] Wire up `--deps-baseline FILE` (a warning if it's unreadable, then every dependency counts as new) and `--fail-on new` (without a baseline, it acts like any).
- [ ] Commit "Compare dependencies with a baseline and fail on new stale ones".

### Task 3: Action, self-test, README
**Files:** `action.yml`, `.github/workflows/action-self-test.yml`, `README.md`.
- [ ] Write `action.yml` with the inputs from the spec.
  - Steps: set up Java, then `installDist` in `$GITHUB_ACTION_PATH`.
  - On pull requests, write the base copies of the deps file and of any `gradle/libs.versions.toml` in its folder or up to 3 folders above to `$RUNNER_TEMP/rhm-base/<same path>`.
  - Run the CLI, append the report to the step summary, then create or update the PR comment.
  - `fail-on: never` turns exit 1 into 0, but keeps exit 2.
- [ ] Self-test workflow: `uses: ./`, `deps: build.gradle.kts`, triggered on pull requests and by hand.
- [ ] README section "Use it in your repo's CI".
- [ ] Check locally: run the CLI in markdown mode on this repo's file, and lint the YAML by parsing it.
- [ ] Commit "Add a GitHub Action for dependency health".
