# Remember Results Between CI Runs Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** `fail-on: changes` in the action: scheduled runs keep history in a run artifact and fail only on news.

**Architecture:** The CLI already keeps history (`--history DIR`, `--fail-on changes`). Task 1 makes its Markdown
report show changes and makes `changes` also fail on registry lookup errors. Task 2 teaches `action.yml` to fetch
the newest history artifact, run with `--history`, and upload it again on default-branch runs; the README follows.

**Tech Stack:** Java 21, JUnit 5; bash in a composite action, `gh`, `actions/upload-artifact@v7`.

**Spec:** `docs/superpowers/specs/2026-12-10-ci-history-design.md`

## Global Constraints

- Existing `fail-on` values (`new`, `any`, `never`) keep their exact behaviour.
- Artifact name: `repo-health-history-<deps path with / and \ replaced by _>`.
- History is read on every non-pull-request run with `fail-on: changes`; uploaded only when the run's branch is the
  repository's default branch.
- No history (none, expired, or API refused): a `::warning::` that says why (naming `permissions: actions: read`
  when the API refuses); the run behaves as a first run.
- Section heading: `### What changed since the last run`.

## Review Focus

1. The run fails on news (exit 1): the history must still be uploaded, or next week fails again on the same news.
2. Scheduled events carry no `repository` payload: the default branch must come from the API, not `github.event`.
3. A deps path with folders (`backend/pom.xml`) gives a valid artifact name and the same name every run.
4. The token lacks `actions: read`: warning, first-run behaviour, and no crash of the step.
5. Two runs at the same time: the later upload wins; nothing fails.

---

### Task 1: Changes in the Markdown report; lookup errors fail `changes`

**Files:**
- Modify: `src/repomonitor/Main.java` (`markdown`, the `--fail-on changes` decision in `main`, help text line for `changes`)
- Test: `test/repomonitor/MainTest.java`

**Interfaces:**
- Produces: `static String Main.markdown(String file, Checker.Report report, int months, Dependencies.Mapping deps,
  Set<String> newNames, Map<String, History.Change> changes, java.time.LocalDate lastRun)` — `changes == null`: no
  history used, no section; `changes != null && lastRun == null`: first run with history. The existing 5-argument
  `markdown(...)` stays and passes `null, null`.
- Produces: `static boolean Main.failsOnChanges(boolean worse, Dependencies.Mapping deps)` = worse, or any
  `Dependencies.lookupFailed` in `deps` (deps may be null).

- [ ] **Step 1: Write the failing tests** in `MainTest` (reuse its `checked`, `failed`, `mapping` helpers):
  - `markdownShowsChanges`: report with `o/old` (stale), `o/gone` (failed), `o/back` (active), `o/same` (stale);
    changes `{o/old: NEWLY_STALE, o/gone: NEW_ERROR, o/back: RECOVERED, o/same: NONE}`, lastRun 2026-12-03 →
    the text contains `### What changed since the last run (2026-12-03)`, lines starting `- 🔴 Newly stale: [o/old]`,
    `- ⚠️ New error: [o/gone]`, `- 🟢 Recovered: [o/back]`, each followed by the repo's dependency names; no line for `o/same`;
    and the section comes before the table (`indexOf("### What changed") < indexOf("| Status |")`).
  - `markdownNoChanges`: all `NONE`, lastRun 2026-12-03 → contains `No changes since the last run (2026-12-03).`
  - `markdownFirstHistoryRun`: changes all `FIRST_CHECK`, lastRun null → contains
    `First run with history: changes since this run will show from the next one.`
  - `markdownWithoutHistory`: the 5-argument call → no `What changed` and no `First run with history`.
  - `changesFailOnLookupErrors`: `failsOnChanges(false, mappingWithUnmapped("crates.io error: 500"))` is true;
    `failsOnChanges(false, mapping("o/a", "a"))` (its unmapped reason "not found on Maven Central") is false;
    `failsOnChanges(true, null)` is true.
- [ ] **Step 2: Run** `./gradlew.bat test` — Expected: compile failure (no 7-argument markdown, no failsOnChanges).
- [ ] **Step 3: Implement.** In `main`, pass `changes` and the newest earlier run's date (`earlier.get(0).checkedAt().toLocalDate()`,
  null when `earlier` is empty) to `markdown` when `--history` was given, else `null, null`; use
  `failsOnChanges(worse, npm)` for `--fail-on changes`. Section: under the summary lines, before the table.
  Help text for `--fail-on changes` adds "or a registry lookup failed".
- [ ] **Step 4: Run** `./gradlew.bat test` — Expected: all pass.
- [ ] **Step 5: Commit** `git commit -m "Show changes in the Markdown report; fail-on changes also fails on lookup errors"`

### Task 2: `fail-on: changes` in the action, with history as a run artifact

**Files:** `action.yml`, `README.md`, `.github/workflows/action-self-test.yml`

**Interfaces:**
- Consumes: CLI `--history DIR --fail-on changes --format markdown` (Task 1 shows the section).

- [ ] **Step 1: action.yml.**
  - `fail-on` description adds `changes`: "on a pull request, like new; otherwise fail only when a dependency's repo
    newly became stale or unreachable since the last run (keeps history between runs; needs `actions: read`)". The
    validation `case` accepts `changes`.
  - In the check step, when `FAIL_ON=changes` and it is not a pull request: fetch history before running —
    `gh api "repos/$REPO/actions/artifacts?name=$NAME&per_page=10"`, first artifact with `expired == false`, then
    `gh run download <its .workflow_run.id> --repo "$REPO" --name "$NAME" --dir "$RUNNER_TEMP/rhm-history"`; any
    failure → `::warning::` (API refusal names `permissions: actions: read`) and go on; add
    `--history "$RUNNER_TEMP/rhm-history" --fail-on changes` to the args. On a pull request with `changes`, use
    `--fail-on new` as for `new`. Write outputs `history-name=<NAME>` and `save-history=true` only when
    `gh api "repos/$REPO" --jq .default_branch` equals `${GITHUB_REF#refs/heads/}`.
  - New step **after** the check and comment steps and **before** `Result`: `actions/upload-artifact@v7` with
    `if: steps.check.outputs.save-history == 'true'`, name from `history-name`, path `${{ runner.temp }}/rhm-history`,
    `retention-days: 90`, `if-no-files-found: ignore`, `overwrite: true`.
  - `Result` step: for `changes`, the error message says "newly stale or unreachable since the last run".
- [ ] **Step 2: Self-test.** In `action-self-test.yml` add a second job `history` on `workflow_dispatch` only, with
  `permissions: actions: read`, that runs `uses: ./` with `deps: build.gradle.kts` and `fail-on: changes`.
- [ ] **Step 3: README.** The scheduled example: `fail-on: changes` explained in the fail-on bullets, the workflow's
  `permissions` adds `actions: read`; one bullet on where history lives (artifact, 90 days, default branch only,
  first run reports everything once).
- [ ] **Step 4: Check** `bash -n` on each `run:` block of `action.yml` (extract with a short script) — Expected: no
  syntax errors; and `./gradlew.bat test` — Expected: all pass.
- [ ] **Step 5: Commit** `git commit -m "Action: fail-on changes, with history kept as a run artifact"`
- [ ] **Step 6 (after merge, with the user's consent to push):** dispatch `Action self-test` on main twice. Expected:
  run 1 warns "no history" and uploads an artifact; run 2 loads it, its summary shows `### What changed since the last
  run` (or "No changes since…"), and it passes.
