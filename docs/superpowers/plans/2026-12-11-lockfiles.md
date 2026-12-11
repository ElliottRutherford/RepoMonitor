# Lock Files Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Read the lock file next to a manifest, so direct dependencies are checked at their installed version and the
packages they pull in are checked for known vulnerabilities.

**Architecture:** a new `LockFiles` class reads each lock format into one `Lock` (direct versions + reachable
transitive packages with their "via"); `Dependencies.read` attaches it to `Parsed`; `Vulnerabilities.annotate` asks
OSV.dev about locked and transitive versions in the same batch; Main and App show the results.

**Tech Stack:** Java 21, JUnit, no new libraries. TOML helpers in `PythonFiles` (`ENTRY`, `strings`, `unbalanced`,
`withoutComment`) and `Json` are reused.

**Spec:** docs/superpowers/specs/2026-12-11-lockfiles-design.md (read the "Settled after the builder check" section too).

## Global Constraints
- No new libraries; nothing from the project is run. A lock file problem never fails or stops a run.
- Notes never contain "error: ". Exit codes and `--fail-on`/`--deps-baseline` unchanged. Transitive findings are not saved in History.
- Texts, word for word: direct `N known vulnerabilit(y|ies) in locked V: IDs`; transitive line
  `<name> <version> (via a, b, c and N more)[ (dev)]: N known vulnerabilit(y|ies): IDs`, or `(pulled in by a dependency)`
  in place of the via part; section title `Vulnerable packages pulled in by your dependencies`; none found
  `No known vulnerabilities in the N packages your dependencies pull in.`; summary suffix
  ` (versions from <lockfile>, N more packages in it)`; notes `<lockfile> couldn't be read (<why>); versions from <manifest>`,
  `package-lock.json is lockfileVersion 1, which isn't read; npm 7 or later writes a newer one`,
  `<file> isn't read yet; versions from <manifest>` (yarn.lock, pnpm-lock.yaml, uv.lock).
- Markdown section: at most 50 lines, then `and N more`; IDs linked to `https://osv.dev/vulnerability/<ID>`.

## Review Focus
1. A lock file that names a direct dependency at a different version than the manifest pins: the lock version is checked, labelled "locked".
2. Two copies of one package (npm nested, Cargo two versions): the direct copy is "locked", the other copy appears as transitive, never twice in one section.
3. A workspace Cargo.lock holding other members' crates: only crates reachable from this manifest's direct dependencies are reported.
4. A dependency cycle in the lock graph (npm peer loops, Cargo dev cycles) terminates.
5. A lock file present but garbled (truncated JSON, half-written TOML): a note, and the run is exactly today's.

---

### Task 1: Lock model, graph walk, package-lock.json, attaching to read()
**Files:** create `src/repomonitor/LockFiles.java`, `test/repomonitor/LockFilesTest.java`; modify `Dependencies.java`.
**Produces:**
- `record LockFiles.Locked(String name, String version, List<String> via, boolean dev)` (via empty = graph unknown).
- `record LockFiles.Lock(String file, Map<String, String> direct, List<Locked> transitive, String note)`; `direct` maps the
  manifest's dependency name to its locked version; a lock that couldn't be used is `new Lock(file, Map.of(), List.of(), note)`.
- `record LockFiles.Node(String name, String version, boolean dev, List<String> deps)` and
  `static List<Locked> reachable(Map<String, Node> nodes, Map<String, String> directIds)` — directIds: manifest name → node id;
  breadth-first from each direct node, `via` = the direct names that reach it in manifest order (cap stored at all, shown at 3),
  `dev` = reached only from dev direct dependencies, direct nodes themselves excluded, cycles visited once.
- `static Lock npm(String text, List<Dependencies.Dependency> direct)`.
- `static Lock near(Path manifest, Dependencies.Parsed parsed)` — finds the lock per the spec's pairs (Task 1: npm only;
  later tasks add theirs), returns null when there is none and nothing to say.
- `Dependencies.Parsed` gains `Lock lock` (3-argument constructor kept, lock null); `Dependencies.read` sets it via `near`.
- [ ] Tests: `npmDirectAndTransitive` (fixture: express ^4 → node_modules/express 4.18.2 depends on qs; node_modules/qs 6.11.0;
  direct map {express=4.18.2}; transitive [qs 6.11.0 via [express]]); `npmNestedCopyIsTransitive` (lodash top-level 4.17.21 direct,
  node_modules/a/node_modules/lodash 4.17.15 → transitive lodash 4.17.15 via [a]); `npmNodeLookupResolution` (a needs b; both
  node_modules/b and node_modules/a/node_modules/b exist → a's edge goes to the nested one); `npmDevOnly` (reached only from a
  devDependency → dev true; reached from both → false); `npmSkipsLinksAndUnreachable`; `npmCycleEnds`; `npmLockfileV1Note`;
  `npmGarbledNote` (note starts `package-lock.json couldn't be read (`); `readAttachesLock` (@TempDir package.json +
  package-lock.json → `Dependencies.read(...).lock().direct()`); `readNotesYarn` (package.json + yarn.lock only → note
  `yarn.lock isn't read yet; versions from package.json`); `readNoLockIsNull`.
- [ ] Fail, implement, full suite passes, commit.

### Task 2: Cargo.lock and composer.lock
**Files:** `LockFiles.java`, `LockFilesTest.java`.
**Produces:** `static Lock cargo(String text, String rootName, List<Dependency> direct)`; `static Lock composer(String text, List<Dependency> direct)`;
`near` handles `Cargo.toml` (same folder, else up to 3 above; rootName from the manifest's `[package] name`, "" if none) and `composer.json`.
Cargo node id `name version`; a dependency string `name`, `name version` or `name version (source)` resolves to the only
version or the named one; `-`/`_` in names compare equal. Entries without `source` are skipped as transitive (workspace/path).
- [ ] Tests: `cargoDirectFromRootEntry` (two serde versions; root lists `serde 1.0.200` → direct 1.0.200, other one transitive
  if reachable); `cargoWorkspaceOnlyReachable` (other member's crate not reported); `cargoMultilineDependencies`;
  `composerRequireGraph` (packages + packages-dev, platform `php`/`ext-*` skipped, dev from packages-dev only);
  `composerVersionKeepsV` (version `v5.4.0` stays as written).
- [ ] Fail, implement, pass, commit.

### Task 3: Gemfile.lock and pubspec.lock
**Produces:** `static Lock gemfile(String text, List<Dependency> direct)`; `static Lock pubspec(String text, List<Dependency> direct)`; `near` handles both.
- [ ] Tests: `gemfileSpecsGraph` (4-space specs, 6-space deps, GIT/PATH skipped); `gemfilePlatformSuffixDropped`
  (`nokogiri (1.16.0-x86_64-linux)` → 1.16.0); `pubspecDirectAndTransitive` (direct main/dev from the lock's `dependency`;
  transitive entries have empty via; only `source: hosted`); `pubspecDevTransitiveNotMarked` (no graph → dev false).
- [ ] Fail, implement, pass, commit.

### Task 4: poetry.lock and Pipfile.lock
**Produces:** `static Lock poetry(String text, List<Dependency> direct)`; `static Lock pipfile(String text, List<Dependency> direct)`;
`near` reads poetry.lock only when pyproject.toml contains a `[tool.poetry` section header, and notes uv.lock as not read yet.
Python names compare with `PythonFiles.normalize`.
- [ ] Tests: `poetryGraph` (`[package.dependencies]` keys, normalized names); `poetryIgnoredWithoutToolPoetry` (@TempDir PEP 621
  pyproject + poetry.lock → lock null); `pipfileDefaultAndDevelop` (`==2.31.0` → 2.31.0, develop → dev, via empty);
  `readNotesUvLock`.
- [ ] Fail, implement, pass, commit.

### Task 5: Checking locked and transitive versions
**Files:** `Vulnerabilities.java`, `Dependencies.java` (Mapping, lookUp), `VulnerabilitiesTest.java`.
**Consumes:** `Parsed.lock()`. **Produces:** `record Dependencies.Vulnerable(LockFiles.Locked pkg, List<String> ids)`;
`Mapping` gains `LockFiles.Lock lock` and `List<Vulnerable> transitive` (existing constructors kept: null, empty);
`Vulnerabilities.annotate(String ecosystem, Mapping m, Map<Dependency, Resolution> facts, LockFiles.Lock lock, Vulnerabilities osv)`
(old 4-arg overload passes null). A direct dependency with a locked version queries it as kind "locked" (replacing "pinned");
newest skipped when equal to it. All transitive packages go in the same batch; only those with IDs are kept, sorted by
ID count descending then name. OSV failure: as today, `transitive` empty and the note set.
- [ ] Tests: `lockedReplacesPinned` (manifest `4.17.15`, lock 4.17.21 → `1 known vulnerability in locked 4.17.21: …`, no pinned
  query for 4.17.15); `lockedEqualsNewestOnce`; `transitiveFindingsSorted`; `transitiveCleanDropped`; `osvFailureNoTransitive`;
  `lookUpPassesLock` not needed (lookUp is a one-line pass-through).
- [ ] Fail, implement, pass, commit.

### Task 6: Showing it
**Files:** `Main.java` (depsSummary, text print, markdown), `App.java` (load dialog), `MainTest.java`.
**Produces:** `static List<String> Main.transitiveLines(Dependencies.Mapping m)` (the plain lines, shared by CLI and App);
the Markdown section via the existing `mdWarning`-style linking. The "N packages" count in the none-found line is
`lock.transitive().size()`. Markdown vulnerability regex also matches `in locked`.
- [ ] Tests: `summaryNamesLockFile`; `summaryShowsLockNote`; `transitiveLinesFormat` (via 1, via 4 → `a, b, c and 1 more`, empty via → pulled in, dev);
  `markdownTransitiveSectionCappedAt50`; `markdownNoTransitiveFindings`; `markdownLockedLinks`.
- [ ] App: dialog opens when anything is unmapped, a lock note exists, or there are transitive findings; lists the lines.
- [ ] Fail, implement, pass, commit.

### Task 7: Docs, self-test, real runs
**Files:** `README.md`, `.github/samples/lockfile/package.json` + `package-lock.json` (real, generated by npm for
`{"dependencies": {"request": "2.88.0"}}` so it holds known-vulnerable transitive packages such as tough-cookie/qs),
`.github/workflows/action-self-test.yml` (matrix entry expecting `request/request`, warn texts `(via request)` and `in locked`).
- [ ] README: lock files section (pairs, what is read, the via text, not read yet list, nothing saved/failed).
- [ ] Real runs (placeholder token): the sample, plus one real lock per other format from a small public project fetched
  into the scratchpad (Cargo, Composer, Gemfile, pubspec, poetry, Pipfile); each must read without a note. Ledger results.
- [ ] Full suite passes; commit.
