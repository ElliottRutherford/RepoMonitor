# npm Dependencies Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Load a local `package.json`, map each direct dependency to its GitHub repo through the npm registry, and check those repos with the existing checker, in both the command line and the desktop app.

**Architecture:** One new class, `NpmRegistry`, turns `package.json` text into a `Mapping` (repo → packages, plus unmapped packages with reasons). `Main` and `App` call it, add the mapped repos to their targets, and show package names next to each repo. `Checker` is unchanged.

**Tech Stack:** Java 21, `java.net.http.HttpClient`, the project's own `Json` class, JavaFX 21, JUnit 5, `com.sun.net.httpserver.HttpServer` for the fake registry.

**Spec:** `docs/superpowers/specs/2026-12-10-npm-dependencies-design.md`

## Global Constraints
- Read only `dependencies` and `devDependencies`. A package listed in both counts once, as non-dev.
- Registry lookup: `GET <base>/<name>/latest`, base `https://registry.npmjs.org`. Scoped names are encoded as `@scope%2Fname`. No auth header: the GitHub token is never sent to npm.
- Unmapped reasons use this exact wording: `not found on npm`, `no repository listed`, `repository not on GitHub: <host>`, `local or non-registry dependency`, `npm registry error: <status or message>`.
- One failed lookup never stops the others. Several packages that share one repo produce one target.
- No change in behavior for anyone who doesn't use `--npm` or "Load package.json…".
- Build and test: `.\gradlew.bat test`, with `JAVA_HOME` set to JDK 21. The existing 57 tests keep passing.
- Don't touch the uncommitted user edits in `App.java` and `RepoHealth.java` beyond what a task needs. Never stage `RepoHealth.java`. Stage `App.java` only in Task 4, and tell the user first that it includes their import reordering.

## Review Focus
1. `package.json` with no `dependencies` or `devDependencies`: an empty mapping and a clear "no dependencies found" message, not a crash. *(Task 1 test, Task 3 and 4 message)*
2. npm registry unreachable (offline or DNS failure): every package is unmapped with `npm registry error: …`. The command line, if no other targets were given, exits 2 with "None of the npm packages could be mapped to a GitHub repo". *(Task 2 test, Task 3)*
3. Repository URLs with trailing extras such as `https://github.com/o/r#readme`, `…/r.git`, `…/r/` or mixed case: all map to `o/r`, with case kept as written. *(Task 1 table)*
4. A file saved with a UTF-8 BOM, as Windows editors sometimes do: it parses. *(Task 1 test)*
5. A scoped package in a monorepo (`repository: {url, directory}`): it maps to the repo root and ignores `directory`. *(Task 2 test)*

---

### Task 1: Parse `package.json` and repository URLs

**Files:**
- Create: `src/repomonitor/NpmRegistry.java`
- Test: `test/repomonitor/NpmRegistryTest.java`

**Interfaces:**
- Produces:
  - `record NpmRegistry.Dependency(String name, String spec, boolean dev)`. `spec` is the version string as written.
  - `static List<Dependency> parse(String packageJsonText)`: dependencies first, then devDependencies, in file order. Throws `IllegalArgumentException("Not a valid package.json: …")` for invalid JSON or a top level that isn't an object.
  - `static String repoFromUrl(String repository)`: returns `owner/name`, or null if the URL isn't on GitHub. Takes a string only.
  - `static String hostOf(String repository)`: the host for the "not on GitHub" reason, for example `gitlab.com`, or `unknown`.

- [ ] **Step 1: Write the failing tests**
  - `parsesBothSectionsInOrder`: a file with `dependencies {a, b}` and `devDependencies {c, a}` gives `[a(dev=false), b(false), c(true)]`. `a` appears once.
  - `emptyAndMissingSectionsGiveNoDependencies`: `{}` and `{"name":"x"}` give an empty list.
  - `stripsByteOrderMark`: `"﻿{\"dependencies\":{\"a\":\"1\"}}"` gives one dependency.
  - `rejectsInvalidJson`: `"{ nope"` and `"[1]"` throw `IllegalArgumentException` whose message starts with `Not a valid package.json`.
  - `repoFromUrlForms`: a table. Each of these gives `o/r`:
    - `git+https://github.com/o/r.git`
    - `git://github.com/o/r.git`
    - `git@github.com:o/r.git`
    - `https://github.com/o/r/tree/main/packages/x`
    - `https://github.com/o/r#readme`
    - `https://github.com/o/r/`
    - `github:o/r`
    - `o/r`
    - `git+ssh://git@github.com/o/r.git`
    
    `https://github.com/Owner/Repo.git` gives `Owner/Repo`.
    
    Each of these gives null: `https://gitlab.com/o/r`, `""`, `not a url`, `https://github.com/o`.
  - `hostOfNonGitHub`: `https://gitlab.com/o/r.git` gives `gitlab.com`, `git@bitbucket.org:o/r.git` gives `bitbucket.org`, and `???` gives `unknown`.

- [ ] **Step 2: Run them and confirm they fail**
  Run: `.\gradlew.bat test --tests repomonitor.NpmRegistryTest`. Expected: a compile failure, because `NpmRegistry` doesn't exist.

- [ ] **Step 3: Implement `parse`, `repoFromUrl` and `hostOf`**
  - Use `Json.parse` and `Json.at`.
  - `repoFromUrl`: strip `git+`, the scheme, `git@`, `www.`, the `github:` prefix, `#…`, a trailing `/` and `.git`. Then take the first two path segments after `github.com`, or the whole string for the `o/r` shorthand. Check the result with `GitHubClient.normalizeRepo`, and return null when it throws.

- [ ] **Step 4: Run the tests and confirm they pass**
  Run: `.\gradlew.bat test --tests repomonitor.NpmRegistryTest`. Expected: PASS.

- [ ] **Step 5: Commit**
  `git add src/repomonitor/NpmRegistry.java test/repomonitor/NpmRegistryTest.java`, then `git commit -m "Parse package.json and GitHub repository URLs"`.

### Task 2: Map dependencies to repos through the registry

**Files:**
- Modify: `src/repomonitor/NpmRegistry.java`
- Test: `test/repomonitor/NpmRegistryTest.java`

**Interfaces:**
- Consumes: `Dependency`, `parse` and `repoFromUrl` from Task 1.
- Produces:
  - `NpmRegistry()`, which uses `https://registry.npmjs.org`, and the package-private `NpmRegistry(String base)`.
  - `record Unmapped(Dependency dependency, String reason)`.
  - `record Mapping(Map<String, List<Dependency>> repos, List<Unmapped> unmapped)`:
    - `repos` is a `LinkedHashMap` in the order each repo is first seen in the file.
    - `int packageCount()` returns the number of mapped plus unmapped packages.
    - `String label(String repo)` returns the names joined with `", "`, plus ` (dev)` if every package for that repo is dev. It returns `""` for a repo that isn't in the map.
  - `Mapping map(List<Dependency> deps) throws InterruptedException`.

- [ ] **Step 1: Write the failing tests** against a fake registry built like `OwnerListTest.fakeGitHub()`, using these paths:
  - `/express/latest` returns `{"repository":{"type":"git","url":"git+https://github.com/expressjs/express.git"}}`.
  - `/@babel%2Fcore/latest` and `/@babel%2Fparser/latest` both return `{"repository":{"url":"https://github.com/babel/babel.git","directory":"packages/x"}}`. The test asserts that the request path really contains `%2F`.
  - `/gone/latest` returns 404.
  - `/bare/latest` returns `{}`.
  - `/lab/latest` returns `{"repository":"https://gitlab.com/o/r"}`.
  - `/flaky/latest` returns 500.
  - `/strings/latest` returns `{"repository":"github:o/strings"}`.

  Tests:
  - `mapsEachKindOfPackage`:
    - repos are `[expressjs/express, babel/babel, o/strings]`.
    - `label("babel/babel")` is `@babel/core, @babel/parser (dev)` when both are dev.
    - the unmapped reasons are exactly `not found on npm` (gone), `no repository listed` (bare), `repository not on GitHub: gitlab.com` (lab) and `npm registry error: 500` (flaky).
    - `packageCount()` is 8.
  - `directSpecsSkipTheRegistry`:
    - `{"x":"github:o/x"}`, `{"y":"o/y#v1"}` and `{"z":"git+https://github.com/o/z.git"}` map without any request reaching the server. Count the requests.
    - `{"l":"file:../l"}`, `{"w":"workspace:*"}` and `{"t":"https://example.com/t.tgz"}` give `local or non-registry dependency`.
    - `{"al":"npm:express@^4"}` looks up `/express/latest` and labels the repo `al`.
  - `unreachableRegistry`: `new NpmRegistry("http://127.0.0.1:1")`. Every package's reason starts with `npm registry error:`, and nothing is thrown.

- [ ] **Step 2: Run them and confirm they fail**
  Run: `.\gradlew.bat test --tests repomonitor.NpmRegistryTest`. Expected: a compile failure, because `map` doesn't exist.

- [ ] **Step 3: Implement `map`**
  - Sort each spec into one of four kinds:
    - direct GitHub: `repoFromUrl(spec)` isn't null, and the spec contains `/` but no `@`, or it starts with `github:`, `git`, or `http` with a github.com host;
    - alias: `npm:`;
    - non-registry: `file:`, `link:`, `workspace:`, or other `git…` and `http…` specs;
    - registry: everything else.
  - Do the registry lookups with a fixed pool of 8 threads. Use one `HttpClient` with a 10-second connect timeout and `followRedirects(NORMAL)`.
  - Collect the results in file order. Shut the pool down in `finally`.

- [ ] **Step 4: Run the tests and confirm they pass**
  Run: `.\gradlew.bat test`. Expected: all tests pass (57 plus the new ones).

- [ ] **Step 5: Commit**
  `git add src/repomonitor/NpmRegistry.java test/repomonitor/NpmRegistryTest.java`, then `git commit -m "Map npm dependencies to GitHub repos"`.

### Task 3: Command-line `--npm`

**Files:**
- Modify: `src/repomonitor/Main.java`. This touches the USAGE text, the `switch` in `main`, the report's `print(...)`, and a new `printNpm(Mapping)`.

**Interfaces:**
- Consumes: `NpmRegistry.parse`, `NpmRegistry.map`, `Mapping.repos/unmapped/label/packageCount`.

- [ ] **Step 1: Add the option**
  - `--npm PATH` goes in the `switch` and can be given once. A second `--npm` is a usage error: `Give --npm only once.`
  - Add a USAGE line under Options: `  --npm FILE          also check the GitHub repos behind a package.json's dependencies`.
  - After the arguments are parsed, if `--npm` was given:
    - Read the file as UTF-8. A missing file or `IllegalArgumentException` goes to `usageError("Could not read " + path + ": " + message)`.
    - Map it and print `printNpm(mapping)` to stdout before checking.
    - Add the mapped repos to `targets`.
  - Zero dependencies prints `npm: no dependencies found in <path>.` If `targets` is still empty, it then exits 2 through `usageError`, using the existing `Give at least one repo…` check.
  - Zero mapped out of a non-zero count, with no other targets: `usageError("None of the npm packages could be mapped to a GitHub repo.")`.

- [ ] **Step 2: Write `printNpm`**
  - First line: `npm: 42 packages, 38 mapped to 35 repos, 4 not mapped:`. When nothing is unmapped, drop `, 4 not mapped` and end the line with `.`.
  - One line per unmapped package: `  <name><" (dev)" if dev>  <reason>`.
  - Then a blank line.

- [ ] **Step 3: Show package names in the report**
  - `print(...)` takes the `Mapping`, or null.
  - In the per-repo line, append `"  (" + label + ")"` after `rest` when the label isn't empty.
  - Put the same text after the repo name in the STALE section header.

- [ ] **Step 4: Check it by hand**
  - Write `build/npm-sample/package.json` with these dependencies:
    - `"express":"^4"`
    - `"request":"^2"`
    - `"left-pad":"^1"`
    - `"local":"file:../x"`
    - devDependencies: `"@babel/core":"^7"` and `"@babel/parser":"^7"`
  - Run: `$env:GITHUB_TOKEN` must be set. Then `.\gradlew.bat check-repos --args="--npm build/npm-sample/package.json --no-ai"`.
  - Expected:
    - an `npm: 6 packages, 5 mapped to 4 repos, 1 not mapped:` line;
    - `local  local or non-registry dependency` is listed as not mapped;
    - `request/request` is STALE with `(request)`;
    - `babel/babel` shows `(@babel/core, @babel/parser (dev))`.
  - Run `.\gradlew.bat check-repos --args="--npm nope.json"`. Expected: exit 2 with `Could not read nope.json`.

- [ ] **Step 5: Commit**
  `git add src/repomonitor/Main.java`, then `git commit -m "Add --npm to check a package.json's dependencies"`.

### Task 4: Desktop app "Load package.json…"

**Files:**
- Modify: `src/repomonitor/App.java`. This touches the sidebar header near line 199, `Row` near line 75, the columns near line 346, the detail pane near line 603, `exportCsv` near line 780, and `addRow` near line 907.

**Interfaces:**
- Consumes: `NpmRegistry`, `Mapping.label`.

- [ ] **Step 1: Add the link and the background lookup**
  - Add `Hyperlink loadNpm = smallLink("Load package.json…")` next to `loadFile`, with the tooltip `Check the GitHub repos behind a package.json's dependencies`.
  - On pick:
    - Parse the file on the FX thread. If it's invalid, call `error("Could not read " + name, message)`.
    - Set `status` to `Looking up N npm packages…` and run `map` in a daemon thread.
    - Back on `Platform.runLater`, store the result in a field `NpmRegistry.Mapping npm` and append its repos to the repository box, the same way `loadReposFromFile` does.
    - Then show the summary: if anything is unmapped, an information dialog `"38 of 42 packages map to 35 GitHub repos. Not mapped:"` followed by one line per package, `name  reason`. Otherwise set `status` to `"42 packages map to 35 GitHub repos."`.
  - If there are zero dependencies, set `status` to `No dependencies found in package.json.`

- [ ] **Step 2: Add the Package column, the detail text and the CSV**
  - `Row` gets `final SimpleStringProperty pkg`, which `addRow` fills from `npm == null ? "" : npm.label(repo)`.
  - Add the column `col("Package", 150, r -> r.pkg)` after Repository, with `explain(...)` text `npm packages that depend on this repo (from Load package.json…)`.
  - When `pkg` isn't empty, the detail pane's source line starts with `npm: <label>. `.
  - `exportCsv` adds a `package` header and value after `repo`.
  - Rows restored from history at startup have an empty `pkg`.

- [ ] **Step 3: Check it by hand**
  - Run `.\gradlew.bat run` and use Load package.json… with `build/npm-sample/package.json`.
  - Expected:
    - the dialog lists `local  local or non-registry dependency`;
    - the box gains `expressjs/express`, `request/request`, `stevemao/left-pad` and `babel/babel`;
    - after Check repositories, the Package column shows the names, and the CSV has a `package` column.

- [ ] **Step 4: Run all the tests**
  Run: `.\gradlew.bat test`. Expected: PASS.

- [ ] **Step 5: Commit**
  Ask the user first, because the user's import reordering in `App.java` would be committed too. Then `git add src/repomonitor/App.java` and `git commit -m "Load package.json in the desktop app"`.

### Task 5: README

**Files:**
- Modify: `README.md`

- [ ] **Step 1:** Add a section `## Check a project's npm dependencies` after "Active forks of stale repos". It covers:
  - what gets read (direct `dependencies` and `devDependencies` only);
  - how packages are mapped (npm registry `repository` field; GitHub specs directly);
  - the unmapped reasons;
  - `--npm FILE` and "Load package.json…";
  - that nothing is sent to npm except package names.
- [ ] **Step 2: Commit**
  `git add README.md`, then `git commit -m "Document npm dependency checks"`.
