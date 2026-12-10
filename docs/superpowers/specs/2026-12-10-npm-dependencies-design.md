# Check a project's npm dependencies

## Why
Repo Health Monitor is a portfolio piece that should grow into a tool a team runs on its own codebases.
Today you must already know which repos to check and type them in. Teams don't think in repos; they think
in "what does our project depend on?". Reading `package.json` turns the pitch into one sentence:
*point it at your project and it tells you which dependencies nobody maintains anymore.*

## Goals
- Load a local `package.json` (desktop app and command line) and check the GitHub repo behind each
  direct dependency, with the existing checker, unchanged.
- Show which package each repo came from.
- Report every package that could not be mapped to a GitHub repo, with the reason. Nothing disappears silently.

## Non-goals (for now)
- Transitive dependencies (`package-lock.json`): hundreds of packages, most not the team's choice.
- `peerDependencies`, `optionalDependencies`, `bundledDependencies`.
- Other ecosystems (Gradle/Maven next, then PyPI).
- Fetching `package.json` from a GitHub repo (approach B). The design keeps it a small later addition.
- Saving the package names in history; the weekly workflow.
- Versions, vulnerabilities, licenses.

## Anti-goals
- Silently dropping a package that could not be mapped.
- Sending the GitHub token to npm.
- Any change in behavior for people who never load a `package.json`.

## Approaches considered
- **A. Read a local `package.json`, map names via the npm registry. Chosen.** Simple, works in a demo
  and in CI where the code is checked out.
- B. Fetch `package.json` from a GitHub repo. More team-like but more API calls and monorepo cases.
  Deferred; A's parser takes text, not a path, so B only adds a fetch.
- C. Use deps.dev for package-to-repo mapping. One API for many ecosystems, but an outside dependency
  and less of our own code to show. Rejected for now.

## Design

### New class `NpmRegistry` (src/repomonitor)
- `record Dependency(String name, boolean dev)`.
- `static List<Dependency> parse(String packageJsonText)`: reads `dependencies` and `devDependencies`
  with the existing `Json` class. A package in both counts once, as non-dev. Throws
  `IllegalArgumentException` with a clear message for invalid JSON or a file that is not an object.
- Version specs decide how a dependency is resolved:
  - normal ranges (`^1.2.0`, `latest`, `*`): look up the package in the registry;
  - `npm:real-name@^1` (alias): look up `real-name`;
  - GitHub specs (`owner/repo`, `github:owner/repo`, `git+https://github.com/owner/repo.git`, with or
    without `#ref`): map directly, no registry call;
  - `file:`, `link:`, `workspace:`, other git hosts, tarball URLs: not mapped, reason "local or non-registry dependency".
- Lookup: `GET https://registry.npmjs.org/<name>/latest` (scoped names: `@scope%2Fname`), no auth header.
  Read the `repository` field, which may be a string or an object with `url`.
- `static String repoFromUrl(String repository)`: turns `git+https://github.com/o/r.git`,
  `git://github.com/o/r.git`, `git@github.com:o/r.git`, `https://github.com/o/r/tree/main/packages/x`,
  `github:o/r` and the `o/r` shorthand into `o/r`, using `GitHubClient.normalizeRepo` for the final
  check; returns null for anything not on GitHub.
- `Mapping map(List<Dependency>)` returns:
  - `Map<String repo, List<Dependency>>`, in file order. Several packages can share one repo
    (monorepos such as `@babel/*`), and that repo is checked once;
  - `List<Unmapped(Dependency, String reason)>`. Reasons: "not found on npm", "no repository listed",
    "repository not on GitHub: <host>", "local or non-registry dependency", "npm registry error: <status>".
- Lookups run several at a time. Builder's call how many, 8 suggested. One failed lookup never stops the others.
- The registry base URL can be passed to a package-private constructor, so tests use a local fake server,
  as `OwnerListTest` does for GitHub.

### Command line (`Main`)
- `--npm PATH` reads the file, maps it, and adds the mapped repos to the targets (alongside any others given).
- Before the usual report it prints "npm: 42 packages, 38 mapped to 35 repos, 4 not mapped:", then one
  line per unmapped package with its reason.
- Each repo line in the report gains its package names, e.g. `expressjs/express  (express)`,
  `babel/babel  (@babel/core, @babel/parser, dev)`.
- `--help` documents the flag. A missing or invalid file is a usage error (exit 2, as today).

### Desktop app (`App`)
- A "Load package.json…" link next to "Load from file…".
- On pick, the lookup runs off the JavaFX thread with status text "Looking up 42 npm packages…". The mapped
  repos are appended to the repository box, as "Load from file…" does today.
- Then a dialog summarizes: "38 of 42 packages map to 35 GitHub repos. Not mapped:" followed by the list
  and reasons. No dialog when everything mapped. The status line says it instead.
- App keeps the repo-to-packages map from the last load. A new **Package** column shows
  "express" or "@babel/core, @babel/parser (dev)". It is blank for repos typed by hand. The detail pane
  shows the same text. A newer load replaces the map.
- "Save as CSV…" includes the Package column. *(My call.)*

### Tests (`NpmRegistryTest`)
- `parse`: both sections, duplicates, aliases, GitHub specs, `file:`/`workspace:`, invalid JSON.
- `repoFromUrl`: a table of the URL forms above, plus GitLab and garbage, which return null.
- `map` against a fake registry: a normal package, a scoped name (checks the `%2F` encoding), 404,
  no `repository`, a GitLab repository, two packages sharing one repo, and a 500 on one package that
  doesn't affect the rest.

## Left to the builder
- How many lookups run at once, and the exact column width and dialog layout.
- Whether `Main` prints package names before or after the existing columns.
- README section wording.
