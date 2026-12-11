# yarn.lock, pnpm-lock.yaml and uv.lock Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Three more lock-file readers feeding the existing `LockFiles.Lock`, so Yarn, pnpm and uv projects get locked
versions and vulnerable pulled-in packages.

**Architecture:** Each reader builds `Map<String, Node>` + direct ids and returns `withDirect(...)` like the 1.6.0
readers; `LockFiles.near` finds the files. Nothing downstream (Vulnerabilities, Main, App) changes.

**Tech Stack:** Java 21, JUnit; reuse `LockFiles.tables`, `PythonFiles` TOML helpers, `reachable`, `withDirect`, `read`.

**Spec:** docs/superpowers/specs/2026-12-11-more-lockfiles-design.md (extends docs/superpowers/specs/2026-12-11-lockfiles-design.md).

## Global Constraints
- No new libraries; nothing run. A lock problem is a note (`<file> couldn't be read (<why>); versions from <manifest>`), never a stopped run.
- Non-registry packages are walked through (Node version "") but not checked, and give no locked version.
- Lock file names in `Lock.file()` exactly: `pnpm-lock.yaml`, `yarn.lock`, `uv.lock`.

## Review Focus
1. A pnpm workspace lock read from a member folder: only that importer's dependencies (and what they reach) are used.
2. pnpm versions with peer suffixes (`18.2.0(react@18.2.0)`) and v9 `snapshots` keys: the checked version is the bare `18.2.0`.
3. yarn.lock entries whose key lists several ranges (`"a@^1.0.0", "a@^1.1.0":`) and scoped names (`"@babel/core@^7"`).
4. Yarn 2+ `npm:` / `workspace:` / `patch:` protocols: only `npm:` entries are checked.
5. uv.lock where a dependency names a version because the lock holds two (`{ name = "x", version = "1.0" }`).

---

### Task 1: pnpm-lock.yaml
**Produces:** `static Lock LockFiles.pnpm(String text, String importer, List<Dependency> direct)`; `importer` is "." or a
relative path with "/" separators. Node id `name@version` (bare); v6 keys `/name@version(peers)` or `/name/version`,
v9 `snapshots` keys `name@version(peers)`; importer entries `name: {specifier, version}` where a `link:` version is walked.
- [ ] Tests: `pnpmV9DirectAndSnapshots` (express 4.18.2 → qs via express), `pnpmV6Packages`, `pnpmPeerSuffixDropped`,
  `pnpmWorkspaceImporterOnly` (importer "packages/web" → other importer's deps not reported), `pnpmLinkWalkedNotChecked`,
  `pnpmGarbledNote`.
- [ ] Fail, implement (a small indentation-based YAML walker private to LockFiles), pass, full suite, commit.

### Task 2: yarn.lock
**Produces:** `static Lock LockFiles.yarn(String text, List<Dependency> direct)`. Entry keys split on ", ", unquoted;
a key `name@range` (scoped: split at the last "@" after position 0); Yarn 2+ key ranges `npm:^1`; direct dependency =
the entry whose keys include `name@<manifest spec>` (Yarn 2+: `name@npm:<spec>`); edges from `dependencies:` /
`optionalDependencies:` lines `name "range"` (v1) or `name: "npm:range"` (2+).
- [ ] Tests: `yarnV1Graph`, `yarnV1MultiRangeKeyAndScoped`, `yarnBerryNpmProtocol`, `yarnBerryWorkspaceWalked`, `yarnGarbledNote`.
- [ ] Fail, implement, pass, full suite, commit.

### Task 3: uv.lock
**Produces:** `static Lock LockFiles.uv(String text, List<Dependency> direct)`. Uses `tables(text, "package")`;
root = package whose `source` has `editable` or `virtual` "."; edges from `dependencies` and every
`optional-dependencies.*` / `dev-dependencies.*` value (inline tables `{ name = "x"[, version = "1.0"] }`), names via
`PythonFiles.normalize`; checked only when `source` contains `registry`.
- [ ] Tests: `uvGraph`, `uvTwoVersionsNamedByVersion`, `uvRootFromEditable`, `uvGitWalked`.
- [ ] Fail, implement, pass, full suite, commit.

### Task 4: Finding the files, docs, samples, real runs
**Modify:** `LockFiles.near`: package.json → package-lock.json, npm-shrinkwrap.json (same folder), else pnpm-lock.yaml,
else yarn.lock in the same folder or up to 3 above (pnpm importer = manifest folder relative to the lock's);
pyproject.toml → poetry.lock (Poetry projects), else uv.lock same folder or up to 3 above. `notYet` removed.
- [ ] Tests: `readFindsPnpmInWorkspaceRoot`, `readFindsYarnLock`, `readFindsUvLock`, `packageLockWinsOverYarn`; the 1.6.0
  tests `readNotesYarn` and `readNotesUvLock` change to expect the locks being read.
- [ ] README lock table gains the three files; the "aren't read yet" line goes. `.github/samples/pnpm/` with a real
  `pnpm-lock.yaml` for `{"dependencies": {"request": "2.88.0"}}` and a self-test entry (`request)\`:` and `locked`).
- [ ] Real runs: one real lock of each kind from a public project (pnpm v9, yarn v1, Yarn 2+, uv), no note expected.
- [ ] Full suite, commit; final review by a fresh reviewer; fixes RED→GREEN.
