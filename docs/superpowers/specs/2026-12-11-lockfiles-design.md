# Lock files: exact versions and vulnerable transitive packages: design

Approved in conversation on 2026-12-11: scope B (transitive packages too, vulnerabilities only), approach 1
(hand-written readers), first round of formats and "pulled in by" text as proposed.

## Intent
Since 1.5.0 the report warns about known vulnerabilities, but most projects declare ranges (`^4.17.0`), so they only
get "unfixed in the newest release". A lock file records what is actually installed. Reading it lets the report say
"vulnerable in the version you have" for direct dependencies, and, where most real vulnerabilities are, find the
vulnerable packages that the direct dependencies pull in. Part of making Repo Health Monitor a team tool: these are the
findings a team acts on, and today they need `npm audit` or similar on top.

## Goals
1. **Found automatically.** When a manifest is loaded (CLI `--deps`, the Action's `deps`, desktop Load dependencies),
   the lock file in the same folder is read if present. Nothing new to configure. Pairs:
   `package.json` → `package-lock.json`, else `npm-shrinkwrap.json`; `Cargo.toml` → `Cargo.lock` (same folder, else up to
   3 folders above, for workspaces); `composer.json` → `composer.lock`; `Gemfile` → `Gemfile.lock`;
   `pubspec.yaml` → `pubspec.lock`; `pyproject.toml` → `poetry.lock`; `Pipfile` → `Pipfile.lock`.
   Maven, Gradle, Go, .NET and requirements files: no lock file (already exact, or out of scope).
2. **Direct dependencies use the locked version** for the vulnerability check in place of the pinned-version rule:
   `N known vulnerabilit(y|ies) in locked V: IDs`. When the manifest pins exactly, the locked version is the same and
   the text says "locked". A direct dependency missing from the lock file (lock out of date) falls back to today's rules.
   The newest-release check is unchanged, and skipped when the newest equals the locked version.
3. **Transitive packages** (in the lock file but not direct dependencies) are checked against OSV.dev only: no registry
   lookup, no repo health check. All versions present are checked (npm can hold one package at several versions).
   Packages from git, path or other non-registry sources, and workspace members, are skipped.
4. **Pulled in by.** Where the lock file records who depends on whom (npm, Cargo, Composer, Gemfile.lock, Poetry), each
   vulnerable transitive package names the direct dependencies whose tree contains it (up to 3, then "and N more"):
   `qs 6.5.2 (via express): 2 known vulnerabilities: GHSA-…, GHSA-…`. pubspec.lock and Pipfile.lock don't record it:
   `(pulled in by a dependency)`. A transitive package reachable only from dev dependencies is marked `(dev)`.
5. **Showing it.**
   - Summary line gains the lock file: `npm: 42 packages, 38 mapped to 35 repos (versions from package-lock.json, 612 more packages in it).`
   - CLI text: a section after the table, "Vulnerable packages pulled in by your dependencies:", one line each.
   - Markdown: a section "### Vulnerable packages pulled in by your dependencies" with a list, IDs linked to osv.dev,
     sorted by number of vulnerabilities, at most 50 lines then "and N more".
   - Desktop: the load summary dialog lists them (the table has one row per repo, and these have no repo).
   - Nothing found: one line "No known vulnerabilities in the N packages your dependencies pull in." (all three).
6. **Problems are reported, never fatal.** An unreadable lock file → summary line "package-lock.json couldn't be read
   (<why>); versions from package.json" and the run carries on as today. lockfileVersion 1 (npm 6) → "package-lock.json
   is lockfileVersion 1, which isn't read; npm 7 or later writes a newer one". yarn.lock, pnpm-lock.yaml or uv.lock
   next to the manifest (and no supported lock) → one line saying it isn't read yet. None of these contain "error: ".
7. README and the self-test: a sample with a lock file whose report must contain a "via" line and a "locked" warning.

## Formats (what is read)
- **package-lock.json / npm-shrinkwrap.json** (lockfileVersion 2 or 3): `packages` map; key `""` is the root; keys
  `node_modules/<name>` and nested `node_modules/a/node_modules/b` (name = after the last `node_modules/`). Each entry:
  `version`, `dev`, `link`, `resolved`, `dependencies`/`optionalDependencies`/`peerDependencies`. Links and entries
  without a registry version are skipped. Who-needs-whom follows Node's lookup (a package's dependency resolves to the
  nearest `node_modules` above it).
- **Cargo.lock**: `[[package]]` with `name`, `version`, `source` (no source = workspace member or path: skipped),
  `dependencies = ["name", "name version", "name version (source)"]`.
- **composer.lock**: `packages` and `packages-dev` arrays: `name`, `version`, `require` (platform entries `php`, `ext-*`,
  `lib-*` skipped).
- **Gemfile.lock**: `GEM` section `specs:` (4-space `name (version)`, 6-space dependency lines); `GIT` and `PATH`
  sections skipped; platform suffixes (`-x86_64-linux`) removed from versions.
- **pubspec.lock**: `packages:` map; each `dependency` ("direct main", "direct dev", "transitive"), `source`
  (only `hosted` checked), `version`.
- **poetry.lock**: `[[package]]` `name`, `version`, `[package.dependencies]` keys; `category`/`groups` for dev when present.
- **Pipfile.lock**: JSON `default` and `develop` maps, `version` `"==x"`.

## Non-goals
- Repo health (staleness) for transitive packages.
- yarn.lock, pnpm-lock.yaml, uv.lock, go.sum, Gradle lockfiles, packages.lock.json in this round.
- Checking that the lock file matches the manifest beyond "direct dependency missing from the lock".
- Fixing advice (which version to upgrade to), severity scores, failing the run on vulnerabilities.

## Anti-goals
- A run that breaks or fails because of a lock file it can't read.
- A warning naming a version the project doesn't have.
- A report so long it buries the repo table (hence the 50-line cap in Markdown).
- Any new library, or running anything from the project.

## Approaches
1. **Chosen: hand-written readers per lock format**, in the project's style (it already reads TOML, YAML-like and JSON
   itself). No install, nothing run.
2. Run OSV-Scanner: least code, but an extra download for every user and the Action, and the tool becomes a wrapper.
3. YAML/TOML libraries: less fiddly, but the project's first outside libraries for simple machine-written formats.

## Left to the builder
Where the readers live and how the parsed lock data joins `Parsed`/`Mapping`; how "via" is computed per format; the
exact CLI layout; test fixtures (small hand-written lock files, plus one real lock file per format for a sanity run).

## Settled after the builder check (Claude's calls, from the goals and anti-goals above)
- **Only what this manifest installs.** Transitive packages are those reachable from this manifest's direct
  dependencies through the lock file's graph; entries nothing reaches (another workspace member's crates, leftovers)
  are left out, so nothing is flagged that the project doesn't install. The "N more packages" count is that reachable
  set. pubspec.lock and Pipfile.lock have no graph and belong to one project, so every registry entry in them counts.
- **Which copy is the direct dependency's.** npm: the top-level `node_modules/<name>` entry. Cargo: the version the
  root package's own entry lists (the `[[package]]` without `source` whose name is the manifest's `[package] name`), or
  the only version when there is one. Composer, Ruby, Poetry, Pipfile, pubspec: one version per name. Other copies of
  the same name that are reachable are checked as transitive packages, under the name and their own version.
- **The lock wins over the manifest.** If the manifest pins 4.17.15 and the lock says 4.17.21, the check uses
  4.17.21 ("locked"): the lock is what is installed.
- **Not saved, no new exit codes.** Transitive findings are not stored in History (the desktop shows them in the load
  dialog, which now also opens when there are findings, not only when something is unmapped). `--fail-on` and
  `--deps-baseline` are unchanged: transitive packages are never "new" dependencies.
- **poetry.lock only for Poetry projects:** read when pyproject.toml has a `[tool.poetry]` section; otherwise any
  poetry.lock beside it is ignored.
