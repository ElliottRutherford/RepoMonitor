# Known minors (1.7.1) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** fix the seven leftover review findings in docs/superpowers/specs/2026-12-11-known-minors-design.md (items 0–6).

**Architecture:** each fix lives in the code that has the problem:
- LockFiles: the read guard, the Gemfile reader, the Cargo, uv and yarn version lookup, and `near()`;
- Vulnerabilities: split requests;
- Dependencies.Mapping and App: the desktop warning lines.

**Tech Stack:** Java 21, JUnit 5, no new libraries.

**Spec:** docs/superpowers/specs/2026-12-11-known-minors-design.md

## Global Constraints

- No new options, flags or output formats. No new libraries.
- Never guess a version. If the lock can't say which one you have, use the build file's version, as today.
- A lock file never stops a run. Any failure while reading one becomes `<file> couldn't be read (<why>); versions from <manifest>`.
- Platform-only packages stay as they are (approved ruling).
- Test command: `./gradlew.bat test -q`. CRLF files: edit with the scratchpad `ed.py` helper.

## Review Focus

1. A Cargo.lock one folder up, where the root Cargo.toml has both `[package]` and `[workspace]`, must still be used. Test in Task 5.
2. When OSV fails on the *direct* request, behavior is unchanged: the note is `vulnerability check failed: …` and there are no transitive results. Test in Task 2.
3. The Yarn single-entry fallback must not give a version to an entry that isn't checked (`workspace:`, git). Test in Task 4.
4. Desktop rows loaded from history (stored warnings text only) must still show their warnings. Test in Task 3.
5. A yarn.lock in the manifest's own folder is used even if that package.json has no `"workspaces"`. Test in Task 5.

---

### Task 1: Read guard and cut-off Gemfile.lock

**Files:**
- Modify: `src/repomonitor/LockFiles.java`: `read(String file, String manifest, Reader reader, String text)` and `gemfile(...)`
- Test: `test/repomonitor/LockFilesTest.java`

- [ ] **Step 1: Write the failing tests**

```java
@Test
void stackOverflowIsANote() {
    LockFiles.Lock lock = LockFiles.read("package-lock.json", "package.json", t -> { throw new StackOverflowError(); }, "{}");
    assertEquals("package-lock.json couldn't be read (it is nested too deeply); versions from package.json", lock.note());
}

@Test
void cutOffGemfileLockIsANote() {
    String text = "GEM\n  remote: https://rubygems.org/\n  specs:\n    rack (3.0.8)\n    rails (7.1.0)\n      rack (>= 2)\n";
    LockFiles.Lock lock = LockFiles.read("Gemfile.lock", "Gemfile", t -> LockFiles.gemfile(t, List.of()), text);
    assertEquals("Gemfile.lock couldn't be read (it ends early); versions from Gemfile", lock.note());
}
```

- [ ] **Step 2: Run them.** `./gradlew.bat test -q --tests 'repomonitor.LockFilesTest'`. Expected: the first test errors with StackOverflowError; the second fails because the note is null.
- [ ] **Step 3: Implement.**
  - In `read(String, String, Reader, String)`, catch `StackOverflowError` and return `couldNot(file, "it is nested too deeply", manifest)`.
  - In `gemfile`, throw `IllegalArgumentException("it ends early")` when the text has no line equal to `DEPENDENCIES`.
- [ ] **Step 4: Run the full suite.** Expected: green. Any existing Gemfile fixture that lacks `DEPENDENCIES` must gain one; ledger it as a Ruling.
- [ ] **Step 5: Commit** with the message "Lock files: deep nesting and cut-off Gemfile.lock are notes".

### Task 2: Keep direct vulnerability results when the pulled-in check fails

**Files:**
- Modify: `src/repomonitor/Vulnerabilities.java`, the 5-argument `annotate`
- Test: `test/repomonitor/VulnerabilitiesTest.java`

- [ ] **Step 1: Write the failing tests**, next to `osvFailureNoTransitive`.
  - `pulledInFailureKeepsDirect`: the fake OSV answers 500 when the request body contains `"qs"`. Otherwise it answers with one vulnerability `GHSA-1` for each query, in the same answer format as the other tests here.
    - Setup: direct `express` with a pinned or locked version, and lock transitive `qs 6.5.2`.
    - Asserts: express's warnings contain `"1 known vulnerability in locked 4.18.2: GHSA-1"` (or the "pinned" form the setup gives); `m.transitive()` is empty; `m.vulnerabilityNote()` equals `"vulnerability check failed for the packages your dependencies pull in: OSV.dev answered 500"`.
  - `directFailureAsToday` (Review Focus 2): the fake answers 500 to every request, with a direct dependency and a transitive package. Asserts: no vulnerability warnings, transitive empty, note `"vulnerability check failed: OSV.dev answered 500"`.
- [ ] **Step 2: Run.** Expected: `pulledInFailureKeepsDirect` fails, because the direct warning is missing and the note differs.
- [ ] **Step 3: Implement.**
  - Call `osv.ids(directQueries)` and turn its results into warnings, in a try whose failure note is as today.
  - Only if that succeeds, call `osv.ids(transitiveQueries)` in its own try, with the new note on failure.
- [ ] **Step 4: Run the full suite.** Expected: green.
- [ ] **Step 5: Commit** with the message "Vulnerabilities: a failed check of pulled-in packages keeps the direct results".

### Task 3: Desktop shows one line per warning

**Files:**
- Modify: `src/repomonitor/Dependencies.java` (Mapping) and `src/repomonitor/App.java`: the detail at about line 640 and the row update at about line 1055
- Test: `test/repomonitor/VulnerabilitiesTest.java`, next to the `warningsFor` test

**Interfaces, produced:**
- `List<String> Dependencies.Mapping.warningLines(String repo)`: one entry per warning, prefixed `"name: "` when the repo has more than one dependency (the same prefix rule as `warningsFor`).
- `static List<String> Dependencies.warningLines(String joined)`: for history rows; splits only on `" | "`, and an empty string gives an empty list.

- [ ] **Step 1: Write the failing tests.** Use the `warningsFor` test's mapping, with core's deprecation changed to `"deprecated: use x; or y"`.
  - `m.warningLines("babel/babel")` equals `List.of("@babel/core: deprecated: use x; or y", "@babel/core: 1 vulnerability unfixed in the newest release 7.1.0: A-1", "@babel/parser: deprecated: y")`.
  - `m.warningLines("o/quiet")` equals `List.of()`.
  - (Review Focus 4) `Dependencies.warningLines("a: deprecated: use x; or y | b: z")` equals `List.of("a: deprecated: use x; or y", "b: z")`.
  - `Dependencies.warningLines("")` equals `List.of()`.
- [ ] **Step 2: Run.** Expected: compile error ("cannot find symbol warningLines").
- [ ] **Step 3: Implement both methods.**
  - The App row keeps a `List<String>` of lines next to its warnings text. A live result sets it from `npm.warningLines(repo)`. A history row sets it from `Dependencies.warningLines(text)`.
  - The detail panel shows `"⚠ " + String.join("\n⚠ ", lines)`, with no `replace` calls.
- [ ] **Step 4: Run the full suite.** Expected: green. Then start the app and check that a row's detail shows its warnings. If the app can't be driven here, ledger that.
- [ ] **Step 5: Commit** with the message "Desktop: one warning line per warning, never split inside one".

### Task 4: Locked version without a root entry; Yarn single-entry fallback

**Files:**
- Modify: `src/repomonitor/LockFiles.java`: `cargo`, `uv` and `yarn`
- Test: `test/repomonitor/LockFilesTest.java` (Cargo) and `test/repomonitor/MoreLockFilesTest.java` (uv, yarn)

**Rules:**
- **Cargo:** when no root entry is found (`rootName` null, or no source-less package has that name), collect the dependency ids named by every *local* package (no `source`). Use the id only if exactly one distinct id has the dependency's key.
- **uv:** always collect over every local package (`source` has `editable` or `virtual`, any path), with the same exactly-one rule. This replaces the single `"."` root.
- **Yarn:** if `idOf` has no key for the dependency, and exactly one node has `name().equals(d.name())`, use that node.
  - `withDirect` already skips nodes with an empty version, so walked entries get no version. Review Focus 3.

- [ ] **Step 1: Write the failing tests.**
  - `cargoVirtualWorkspaceOneVersionNamed`: two local packages `a` (deps `"serde 1.0.200"`) and `b` (deps `"log"`). The registry has `serde` 0.9.0 and 1.0.200, plus `log`. `LockFiles.cargo(text, null, List.of(dep("serde","1",false)))` gives direct `{serde=1.0.200}`.
  - `cargoVirtualWorkspaceTwoVersionsNamed`: as above, but `b` deps `"serde 0.9.0"`. Direct is `{}`.
  - `uvMemberDependency`: the UV fixture plus a package `core` 0.1.0 with `source = { editable = "libs/core" }` and dependencies `[{ name = "numpy", version = "1.26.4", source = { registry = "https://pypi.org/simple" } }]`, with numpy removed from myproj's dependencies. `LockFiles.uv(text, List.of(dep("numpy", ">=1", false)))` gives direct `{numpy=1.26.4}`.
  - `uvTwoLocalsDisagree`: the same `core` package, with myproj keeping numpy 2.1.0. Direct is `{}`.
  - `yarnResolutionsFallback`: `LockFiles.yarn(BERRY, List.of(dep("ms","^2.0.0",false)))` gives direct `{ms=2.1.2}`. `LockFiles.yarn(YARN1, List.of(dep("left-pad","^1.0.0",false)))` gives direct `{left-pad=1.3.0}`.
  - `yarnFallbackNeverChecksWalked` (Review Focus 3): `LockFiles.yarn(BERRY, List.of(dep("mine","^0.1.0",false)))` gives direct `{}`.
- [ ] **Step 2: Run.** Expected: `cargoVirtualWorkspaceOneVersionNamed`, `uvMemberDependency` and `yarnResolutionsFallback` fail. The rest may pass already, which is fine because they pin behavior.
- [ ] **Step 3: Implement the three rules.**
- [ ] **Step 4: Run the full suite.** Expected: green. `uvTwoVersionsNamedByVersion` and `cargoDirectFromRootEntry` stay unchanged.
- [ ] **Step 5: Commit** with the message "Lock files: workspace members' locked versions, Yarn resolutions fallback".

### Task 5: A lock above is used only by a declared workspace

**Files:**
- Modify: `src/repomonitor/LockFiles.java`: `near()`, plus a new `private static boolean declaresWorkspace(Path folder, String lockName)`
- Modify: `README.md`, the lock-file table rows for package.json, pyproject.toml and Cargo.toml ("a workspace root up to 3 folders above")
- Test: `test/repomonitor/MoreLockFilesTest.java` and `test/repomonitor/LockFilesTest.java`

**Rule:** a lock in the manifest's own folder is always used. A lock in a folder above is used only if `declaresWorkspace(folder, lockName)`:
- pnpm-lock.yaml: `pnpm-workspace.yaml` exists;
- yarn.lock: that folder's package.json contains `"workspaces"`;
- uv.lock: that folder's pyproject.toml has a line starting `[tool.uv.workspace]`;
- Cargo.lock: that folder's Cargo.toml has a line starting `[workspace]`.

Otherwise the search continues upward. If nothing is found, `near()` returns null, so there is no note.

- [ ] **Step 1: Write the failing tests and update existing ones.**
  - `pnpmLockAboveWithoutWorkspaceIgnored`: `dir/pnpm-lock.yaml` (PNPM9), manifest at `dir/examples/x/package.json`. The lock is null.
  - `yarnLockAboveNeedsWorkspaces`: `dir/yarn.lock` (YARN1) and `dir/package.json` `{"name":"r"}`. Manifest at `dir/packages/a/package.json` → null. After rewriting `dir/package.json` as `{"workspaces":["packages/*"]}` → `lock.file()` equals `"yarn.lock"`.
  - `uvLockAboveNeedsWorkspace`: `readFindsUvLockAbove` without a root pyproject gives null.
  - `yarnLockSameFolderNoWorkspaces` (Review Focus 5): the existing `readFindsYarnLock` already covers this; leave it unchanged.
  - `cargoLockAboveInPackageAndWorkspaceRoot` (Review Focus 1): `dir/Cargo.toml` is `[package]\nname = "app"\n\n[workspace]\nmembers = ["crates/core"]\n`, plus `dir/Cargo.lock`, and the manifest is `dir/crates/core/Cargo.toml`. `lock.file()` equals `"Cargo.lock"`.
  - Update `readFindsPnpmInWorkspaceRoot` to write `dir/pnpm-workspace.yaml` (`packages:\n  - 'packages/*'\n`).
  - Update `readFindsUvLockAbove` to write `dir/pyproject.toml` with `[tool.uv.workspace]\nmembers = ["libs/*"]\n`.
  - Add `[workspace]` to any LockFilesTest Cargo fixture whose lock sits above the manifest. Ledger each update as a Ruling.
- [ ] **Step 2: Run.** Expected: the new negative tests fail, because a lock is found.
- [ ] **Step 3: Implement** `declaresWorkspace` and use it in the pnpm, yarn, uv and cargo loops whenever `up > 0`. If the workspace file can't be read, that's false.
- [ ] **Step 4: Run the full suite.** Expected: green. Then run the CLI with a placeholder token on the four real locks in the scratchpad's `reallocks3` folder. Expected: the same "versions from" lines as before.
- [ ] **Step 5: Commit** with the message "Lock files: a lock above the project counts only for a declared workspace; README".
