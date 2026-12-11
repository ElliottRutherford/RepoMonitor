# Repo Health Monitor

[![GitHub Marketplace](https://img.shields.io/badge/Marketplace-Repo%20Health%20Monitor-2ea44f?logo=github)](https://github.com/marketplace/actions/repo-health-monitor-dependency-check)
[![Latest release](https://img.shields.io/github/v/release/ElliottRutherford/RepoMonitor)](https://github.com/ElliottRutherford/RepoMonitor/releases/latest)

Flags GitHub repos that nobody has looked after in N months (default 6) and asks Claude whether each
stale one looks abandoned, finished, or slow-moving. Point it at your project's build file and it tells you
which dependencies come from repos nobody maintains anymore, in a desktop app, on the command line, or on
every pull request as a GitHub Action.

![The desktop app after checking a Maven project's dependencies: two active repos, one stale (no upkeep since 2013), two archived](docs/screenshot.png)

**Download** the app, with its own Java built in, from the [latest release](https://github.com/ElliottRutherford/RepoMonitor/releases/latest):
- **Windows:** [repo-health-monitor-app.zip](https://github.com/ElliottRutherford/RepoMonitor/releases/latest/download/repo-health-monitor-app.zip): unzip it and run `Repo Health Monitor.exe`.
- **macOS** (Apple silicon): [repo-health-monitor-app-macos.zip](https://github.com/ElliottRutherford/RepoMonitor/releases/latest/download/repo-health-monitor-app-macos.zip): unzip it and open `Repo Health Monitor.app`. It isn't signed, so the first time, right-click it and choose Open (or allow it under System Settings → Privacy & Security).
- **Linux** (x64): [repo-health-monitor-app-linux.tar.gz](https://github.com/ElliottRutherford/RepoMonitor/releases/latest/download/repo-health-monitor-app-linux.tar.gz): unpack it and run `Repo Health Monitor/bin/Repo Health Monitor`.

Or [use it in your repo's CI](#use-it-in-your-repos-ci-github-action).

## What counts as "stale"
A repo is **active** if a person did any of these within the window:
- a commit to the default branch
- a release
- a merged pull request opened by a person
- a comment on an issue or PR by the owner, an org member, or a collaborator

Bot activity (Dependabot, Renovate, GitHub Actions and other `[bot]` accounts) does not count, and
neither do pushes to other branches, so a repo kept "alive" only by automated dependency bumps shows
as stale. The app shows which signal was the most recent ("From" column) and lists every signal in
the detail pane. The checks look at the last 100 commits, 100 recently updated closed PRs and 100
recent comments, which is plenty for judging a months-long window.

Needs JDK 21. Gradle (through the included wrapper) downloads JavaFX and the Anthropic Java SDK for you.

## Where the GitHub token comes from (it is never in the source code)
- **Desktop app:** paste it once and tick "Remember keys on this computer". It is saved with
  `java.util.prefs.Preferences` in your OS user profile, not in this project. Untick the box and
  run again to forget it. The `GITHUB_TOKEN` environment variable, if set, takes priority.
  The app also remembers the last repo list and month setting.
- **GitHub Actions:** the workflow gets a temporary built-in token for each run. Nothing to store.
- A personal token needs only read access to the repos you check.
- New to tokens? The app has a "How do I get a token?" link next to the token field with a short guide.
  You can also go straight to https://github.com/settings/personal-access-tokens/new

## Active forks of stale repos
When a repo is stale, people have often carried on in a fork. For each stale repo the app looks at its
100 most-starred forks and shows the best ones where work continues:

- pushed to within the staleness window, after the fork was made (a fork nobody touched doesn't count);
- not archived, with at least 3 stars (so personal copies and tutorial forks are left out);
- with commits the original doesn't have. GitHub compares the top 5 with the original, and forks that
  only mirror it are dropped. If GitHub can't compare them (huge or unrelated histories), the fork is
  kept without a count.

Best first: most stars, then most recent push. Up to 3 are listed. Example: for `request/request`
(stale since 2020) it finds `postmanlabs/postman-request`, hundreds of commits ahead and still updated.

The app shows the best fork in an **Active fork** column and as a link in the detail panel (right-click
a row for **Open active fork**); all of them are listed in the report, which Claude also reads. The
command line prints them under each stale repo. Forks are only looked up for stale repos, at 1 to 6 extra
GitHub API calls each. Untick **Suggest active forks of stale repos**, or pass `--no-fork-search`, to skip it.

## Check a project's dependencies
Point it at a build file and it checks the GitHub repo behind each direct dependency, so you see which
of your dependencies nobody maintains anymore. It reads `package.json` (npm), `requirements*.txt` and
`pyproject.toml` and `Pipfile` (Python), `pom.xml` (Maven), `build.gradle` / `build.gradle.kts` (Gradle),
`libs.versions.toml` (a Gradle version catalog), `go.mod` (Go), `Cargo.toml` (Rust), `Gemfile` (Ruby), `composer.json` (PHP), `.csproj`/`.fsproj`/`.vbproj` or `packages.config` (.NET) and `pubspec.yaml` (Dart and Flutter).

- **Desktop app:** **Load dependencies…** next to "Load from file…". The repos are added to the list, a
  **Dependency** column shows which dependency each repo came from, and a dialog lists any it couldn't map.
- **Command line:** `--deps path/to/pom.xml` (or any of the files above), alone or with other targets.
  `--npm` still works as another name for it. It prints a summary such as
  `maven: 42 dependencies, 38 mapped to 35 repos, 4 not mapped:` before the check, and the dependency names
  after each repo.

How it works:
- Build files are read as text. Nothing in your project is run: no Gradle, no Maven, no npm scripts.
- Only direct dependencies are read, not lock files or what they pull in. Test-only dependencies
  (`devDependencies`, `<scope>test</scope>`, `testImplementation`) are marked `(dev)`.
- **npm:** each package is looked up at `registry.npmjs.org/<name>/latest`, and its `repository` field gives
  the GitHub repo. Dependencies that already point at GitHub (`github:owner/repo`, `owner/repo#tag`, a
  github.com git URL) need no lookup.
- **Python:** each package is looked up at `pypi.org/pypi/<name>/json`. Its source or repository link
  (or any github.com link, then the homepage) gives the GitHub repo. `pyproject.toml` is read from
  `[project]` dependencies and optional-dependencies, `[dependency-groups]` and Poetry's dependency tables;
  a `Pipfile` from `[packages]` and `[dev-packages]` (`Pipfile.lock` isn't read).
  Entries in a `requirements-dev.txt` or `requirements-test.txt`, test/dev/lint/docs groups and Poetry dev
  groups are marked `(dev)`. `-r` includes aren't followed: load each file on its own. `setup.py` isn't
  read, because it's code.
- **Maven and Gradle:** each `group:artifact` is looked up on Maven Central (`repo1.maven.org`): the newest
  release's POM, its `<scm>` and `<url>`, then its parent POMs (up to 5). For Gradle, `libs.` references are
  resolved through `gradle/libs.versions.toml` in the build file's folder or up to 3 folders above.
- **Go:** `go.mod`'s `require` lines are read; `// indirect` ones (everything they pull in) are skipped, and a
  `replace` checks the module that replaces it (a local folder is listed as not checked). `github.com/...`
  modules need no lookup. Others are looked up the way `go get` does: the `go-import` tag at
  `https://<module>?go-get=1` (`google.golang.org/grpc` → `grpc/grpc-go`, `k8s.io/client-go` →
  `kubernetes/client-go`). `golang.org/x/*` modules live on Google's Git server and are checked through
  their official GitHub mirror (`golang/net`); their pull requests happen elsewhere, but every commit counts.
- **Rust:** `Cargo.toml`'s `[dependencies]`, `[dev-dependencies]` and `[build-dependencies]` are read,
  including their `[target.<cfg>.…]` and `[workspace.dependencies]` forms; dev and build dependencies are
  marked `(dev)`. A renamed crate (`package = "…"`) is looked up by its real name, a github.com `git`
  dependency needs no lookup, and `path` or other-registry dependencies are listed as not checked
  (`Cargo.lock` and workspace members aren't read: load each member's `Cargo.toml` on its own). Each crate is
  looked up at `crates.io/api/v1/crates/<name>`, and its `repository` (or a GitHub homepage) gives the repo.
  crates.io allows one request per second, so crates are looked up one per second: 40 crates take about 40 s.
- **Ruby:** a `Gemfile` is Ruby code, so it is read as text and never run: `gem` lines, `group … do … end`
  blocks and `group:` / `groups:` options (gems outside `:default` and `:production` are marked `(dev)`). A
  `github:` gem or a github.com `git:` gem needs no lookup; `path:` gems, other git hosts and gems from another
  `source` are listed as not checked, and so is `gemspec` (its dependencies are in the `.gemspec`, which is code).
  Lines a text reader can't follow, such as gem names in variables, are skipped. `Gemfile.lock` isn't read. Each
  gem is looked up at `rubygems.org/api/v1/gems/<name>.json`, and its source code link (then its homepage, then
  its bug tracker) gives the repo. RubyGems allows 10 requests per second, so lookups are spaced 0.1 s apart.
- **PHP:** `composer.json`'s `require` and `require-dev` (marked `(dev)`) are read; PHP itself, extensions
  (`ext-*`, `lib-*`) and Composer's own entries are skipped. Each package is looked up in Packagist's static file
  `repo.packagist.org/p2/<vendor>/<name>.json`: the newest version's source link (then its support link, then its
  homepage) gives the repo. Packages from custom `repositories` (local folders, private servers) can't be told
  apart by name, so they are still looked up on Packagist; if `"packagist.org": false` turns Packagist off, every
  package is listed as not checked. `composer.lock` isn't read.
- **.NET:** a project file's `<PackageReference>` items are read as XML (nothing is built); a missing version comes
  from `Directory.Packages.props` in the project's folder or up to 3 folders above, whose `GlobalPackageReference`
  items are added too. Packages marked `PrivateAssets="all"` (analyzers, build tools) are marked `(dev)`, and so are
  `developmentDependency` entries of the older `packages.config`. Conditions are ignored: every package is read once.
  Each package's newest stable version on nuget.org gives the repo (its `.nuspec` repository link, then its project
  link). Load one project at a time: `.sln` files and `packages.lock.json` aren't read.
- **Dart/Flutter:** `pubspec.yaml`'s `dependencies` and `dev_dependencies` (marked `(dev)`) are read;
  `dependency_overrides` only changes versions, so it's ignored, and so are SDK entries such as `flutter` and
  `flutter_test`. A `git:` dependency on GitHub is used directly; other `git:` and `path:` dependencies can't be looked
  up, and neither can packages `hosted:` on another server. Each package's newest version on pub.dev gives the repo
  (its `repository` link, then its `homepage`, then its `issue_tracker`). `pubspec.lock` and pub workspaces aren't read.
- Dependencies from one repo (such as `@babel/*` or the Jackson modules) are checked once.
- Only dependency names (and, for OSV.dev, their versions) go to npm, PyPI, Maven Central, crates.io, RubyGems, Packagist, NuGet, pub.dev, OSV.dev or a Go module's own domain; your GitHub token
  never does.
- Dependencies that can't be checked are listed with the reason, for example `not found on npm`,
  `not found on PyPI`, `not found on Maven Central`, `not found on crates.io`, `not found on RubyGems`, `not found on Packagist`, `not found on NuGet`, `not found on pub.dev`, `not on pub.dev (hosted at <host>)`, `no repository listed`, `GitHub link isn't a repo: <link>`, `repository not on GitHub: <host>`,
  `local or non-registry dependency`, `name set by a variable` or
  `not a Maven dependency this tool can read` (such as `project(":core")` or `files(...)`).

### Warnings: deprecated packages and known vulnerabilities
Next to each dependency, a **Warnings** column (desktop app and CI comment) or a `warning:` line (command line) says:

- **Deprecated by its author**, from the page the lookup already read: npm's `deprecated` message
  (`deprecated: request has been deprecated, …`), pub.dev's discontinued flag (`discontinued; use … instead`),
  Packagist's `abandoned` (`abandoned: use symfony/mailer instead`) and a Maven relocation
  (`moved to com.mysql:mysql-connector-j`). PyPI, crates.io, RubyGems, NuGet and Go have no such flag here.
- **Known vulnerabilities** from [OSV.dev](https://osv.dev), asked once per run for all packages:
  - in the version your build file pins exactly (`2 known vulnerabilities in pinned 4.17.15: GHSA-…, CVE-…`):
    a plain version in Maven, Gradle, .NET and Go, `==` in Python, a full `1.2.3` in npm, a bare version in Composer and Dart,
    `=1.2.3` in Cargo (all three parts), `= 1.2.3` or a bare version in Ruby. Ranges such as `^4.17.0` aren't guessed at.
  - in the package's newest release (`1 vulnerability unfixed in the newest release 2.88.2: GHSA-…`), for every
    package but Go modules. Shown once when that is the version you pin.

In the CI comment each ID links to its page on osv.dev. Packages that couldn't be mapped to a repo show their
warnings in the "not checked" list. Warnings never fail a run. If OSV.dev can't be reached, the report says
`vulnerability check failed: …` and everything else carries on.

### Lock files: the versions you have, and what your dependencies pull in
When the build file has a lock file beside it, it is read too. Nothing to set up:

| Build file | Lock file read |
|---|---|
| package.json | package-lock.json or npm-shrinkwrap.json (npm 7 or later); else pnpm-lock.yaml or yarn.lock (classic or Yarn 2+), in the same folder or in a workspace root up to 3 above |
| Cargo.toml | Cargo.lock, in the same folder or in a workspace root up to 3 above |
| composer.json | composer.lock |
| Gemfile | Gemfile.lock |
| pubspec.yaml | pubspec.lock |
| pyproject.toml | poetry.lock, for Poetry projects; otherwise uv.lock, in the same folder or in a workspace root up to 3 above |
| Pipfile | Pipfile.lock |

- Each dependency is checked at the version the lock file holds (`1 known vulnerability in locked 2.88.0: GHSA-…`),
  even when the build file says `^2.88.0`.
- The packages your dependencies pull in are checked against OSV.dev too (not for upkeep: that would be hundreds of
  repos). Only those your own dependencies lead to count; in a workspace lock, other projects' packages are left out.
  The vulnerable ones get their own section, naming the dependency that brings each in:
  ```
  Vulnerable packages pulled in by your dependencies:
    qs 6.5.6 (via request): 2 known vulnerabilities: GHSA-…, GHSA-…
  ```
  pubspec.lock and Pipfile.lock don't record who needs whom, so their lines say `(pulled in by a dependency)`.
- A lock file in a folder above counts only if that folder sets up a workspace (`pnpm-workspace.yaml`, `"workspaces"` in
  package.json, `[tool.uv.workspace]` or `[workspace]` in Cargo.toml). In a pnpm workspace only your project's own
  section of the lock counts. A lock file that can't be read gets a note
  in the summary and the build file's versions are used; it never stops a run.
- Packages pulled in never fail a run, never count as "new" for `--fail-on new`, and aren't saved in the history.

## Claude's assessment (optional)
For each **stale** repo, Claude Opus 5.5 (`claude-opus-5-5`) reads the facts the app collected and
answers ABANDONED, FINISHED or SLOW-MOVING with two or three sentences of reasons. Active repos are not
sent. It runs with low effort to keep it quick and cheap. Server-side fallbacks are turned on: if Claude's
safety checks decline a request, Anthropic reruns it on another model instead of returning nothing. Busy or
rate-limited moments are retried twice by the SDK. Calls are billed to your Anthropic account.

Signing in, in order of preference:
- **Your own computer:** run `ant auth login` once (a Claude Console account; no key to copy).
- **Or** set the `ANTHROPIC_API_KEY` environment variable, or paste a key into the field under
  "Ask Claude to judge stale repos" in the app (saved only if "Remember keys" is ticked).
- **GitHub Actions:** add a repository secret named `ANTHROPIC_API_KEY`. Without it the workflow runs
  with `--no-ai`.

Untick "Ask Claude" in the app, or pass `--no-ai`, to skip it entirely.

If the sign-in fails (no key, a rejected key, no access to the model, or no credit left), the app stops
asking Claude for the rest of that check instead of failing the same way for every stale repo. The final
status line, or the end of the command-line report, says why.

## The desktop app
New here? The app walks you through it: the sidebar is numbered in the order you fill it in (repositories,
GitHub token, months, check), an empty window shows a checklist with a **Try an example** button, and
**? Guide** (or F1) opens setup steps and an explanation of every column. Hover over any button, option,
card or column title for a one-line explanation.

- Enter repos on the left (or **Load from file…**, e.g. `repos.txt`), paste a token, and click
  **Check repositories** (or press Ctrl+Enter). **Cancel** stops a long run.
- Cards at the top count active, stale and failed repos. Filter the table by name, or use **Show stale only** / **Show changes only**.
- Status and AI verdict are color-coded. Click a row for the full report; double-click it (or right-click)
  to open it on GitHub or copy its name or report.
- **Save as CSV…** saves the rows currently shown.
- The app remembers past checks (see below) and opens showing the last results.

## Remembering past runs
Every finished check is saved, so each repo is compared with the last time it was checked:

| Change | Meaning |
|---|---|
| **Newly stale** | was active, now stale |
| **Recovered** | was stale, now active |
| **New error** | could be checked before, now cannot |
| **New** | first time this repo was checked |

A one-off error in between does not count as a change: stale/active is compared with the last result
that was not an error.

- **Desktop app:** history lives in `~/.repo-health-monitor/history` (your user folder, not this
  project). It opens with the last results, shows a Change column, a "Changed since last check" card, a
  **Show changes only** filter, and a timeline per repo ("Stale Dec 6 · Active Nov 29 … (stale since Dec 6)").
  **Clear history…** above the results deletes it (after asking) and clears the table; the repository
  list, keys and settings are kept. Cancelled checks are not saved.
- **Command line:** pass `--history DIR` to save runs there and print a "Changes since earlier runs"
  section first. Add `--fail-on changes` to exit 1 only when something got worse (newly stale, new error,
  or a new repo that is stale or failing) instead of whenever any repo is stale.
- Only the last 30 runs are kept. Changing the month window between runs can itself turn repos stale or
  active, and that shows up as a change.

## Start the app without Gradle or a JDK
Build a self-contained copy once:

    ./gradlew packageApp

This makes `build/app/Repo Health Monitor/` with `Repo Health Monitor.exe` (on Windows) and its own copy
of Java and JavaFX inside, about 150 MB. Double-click the `.exe` to start it; pin it to the taskbar or
Start menu like any program. Nothing else has to be installed, and `JAVA_HOME` doesn't matter. The folder
can be moved anywhere, as long as it stays together. `./gradlew packageZip` puts it in
`build/distributions/repo-health-monitor-app.zip` (about 85 MB) to copy to another computer with the same OS.

Saved settings, keys and history are stored in your user profile, not in that folder, so a rebuilt copy
picks them up. jpackage can also make a `.msi` installer with Start-menu entries, but on Windows that needs
the WiX Toolset installed, which this build doesn't assume.

## Build and run from source
From this folder (on Windows use `gradlew` instead of `./gradlew`). `JAVA_HOME` must point to a JDK 21.

    ./gradlew run              # the desktop app
    ./gradlew test             # the unit tests
    ./gradlew installDist      # puts the app and its libraries in build/install/repo-health-monitor

## Command-line version

    export GITHUB_TOKEN=...
    ./gradlew check-repos --args="owner/repo other/repo --months 6"
    ./gradlew check-repos --args="owner/repo --no-ai"
    ./gradlew check-repos --args="my-org/* --include-archived"
    ./gradlew check-repos --args="my-org/* --history ./history --fail-on changes"
    ./gradlew check-repos --args="--help"

After `installDist` you can also skip Gradle (keep the quotes: the `*` is Java's classpath wildcard):

    java -cp "build/install/repo-health-monitor/lib/*" repomonitor.Main owner/repo

Repos can be written as `owner/name`, a `https://github.com/owner/name` URL, or with a trailing `.git`;
duplicates are checked once. The output lists every repo on one line, then details for the stale ones.

## Checking a whole organization or user
Write `owner/*` (or `https://github.com/owner`) to check every repository of that user or organization,
private ones included if the token can see them. Forks and archived repos are skipped unless you tick
the boxes in the app or pass `--include-forks` / `--include-archived`.

- Four repos are checked at a time. Each takes about 6 GitHub API calls (up to 12 for a stale repo when
  looking for forks), so a run is capped at 300 repos
  (`--max N` to change it) to stay inside the 5,000 calls/hour a token gets. If the hourly limit runs low
  anyway, the remaining repos are reported as skipped with the time the limit resets.
- When GitHub asks the app to slow down (a 429, or its "secondary rate limit" for bursts of requests),
  every check pauses together for the time GitHub gives, or a minute (then two) if it gives none, and
  retries up to twice. The status bar says so while it waits.
- Claude is asked only about **stale** repos, two at a time: a verdict on an active repo adds little,
  and it keeps the cost down.

Exit codes: `0` all good, `1` something to look at (by default: any repo stale or could not be checked;
with `--fail-on changes`: something got worse since the last run), `2` bad arguments or no token.

## Use it in your repo's CI (GitHub Action)
It's on the GitHub Marketplace as [Repo Health Monitor dependency check](https://github.com/marketplace/actions/repo-health-monitor-dependency-check).
Check your own project's dependencies on every pull request and every week. Add
`.github/workflows/dependency-health.yml` to your repo:

```yaml
name: Dependency health
on:
  pull_request:
    paths: ["pom.xml"]            # your build file
  schedule:
    - cron: "0 13 * * 1"          # Mondays 13:00 UTC
  workflow_dispatch:
permissions:
  contents: read
  pull-requests: write            # for the pull request comment
  actions: read                   # for fail-on: changes, to find the last run's history
jobs:
  deps:
    runs-on: ubuntu-latest
    steps:
      - uses: actions/checkout@v7
      - uses: ElliottRutherford/RepoMonitor@v1
        with:
          deps: pom.xml
          fail-on: changes
```

- The report (a table of each dependency's repo, its status and last upkeep) goes to the run's summary. On a
  pull request it is also posted as one comment, updated on later pushes.
- **fail-on** `new` (default): a pull request fails only if a dependency it *adds* comes from a stale or
  unreachable repo, so a project that already uses an old library isn't blocked on every change. The
  action compares with the base branch's copy of the build file (and of `gradle/libs.versions.toml`).
  Scheduled runs have no base branch, so there `new` acts like `any`: fail on any stale or unreachable
  dependency. `never`: report only.
- **fail-on** `changes` (as in the example): pull requests work like `new`. Other runs fail only on news: a
  dependency's repo that became stale or unreachable since the last run, or a registry that couldn't be asked.
  The report starts with "What changed since the last run". A repo that was already stale last week stays
  quiet, so a failed weekly run always means something new.
  - The history travels between runs as an artifact named `repo-health-history-<build file>`, kept 90 days.
    Only runs on the default branch save it. It needs `actions: read` in the workflow's permissions.
  - The first run (or one after more than 90 days without runs, or without `actions: read`) has no history:
    it fails on anything stale or unreachable, like `any`, and says why in a warning. Later runs fail only on news.
- Other inputs: `months` (default 6), `anthropic-api-key` (optional, e.g. `${{ secrets.ANTHROPIC_API_KEY }}`,
  for Claude's verdicts), `github-token` (default: the run's built-in token), `comment` (`"false"` to skip it).
- One build file per step: add a step for each.
- Nothing in your project runs: the build file is read as text.
- Pull requests from forks get a read-only token, so they get no comment; the summary and the pass/fail
  result still work.
- The action builds this tool on each run. Gradle and the libraries it downloads are kept in an Actions
  cache of their own (`repo-health-monitor-gradle-…`, a few hundred MB of the repository's cache space),
  so only the first run, and the first after this tool's build files change, downloads them. It sets up Java 21, which later
  steps in the same job then use too: run it in its own job (as above) or set up your Java again after it.
- This repository must be public for other people's repos, or any public repo, to use the action. While
  it is private, it works only from its owner's other *private* repos, after allowing it under
  Settings → Actions → General → Access.
- If the registry (npm, PyPI, Maven Central, crates.io, RubyGems, Packagist, NuGet or pub.dev) can't be reached, the dependencies it couldn't look up are
  listed in the report and the run fails, rather than passing without checking them.
- `.github/workflows/action-self-test.yml` runs the action on this project's own `build.gradle.kts`.

## Scheduled run with GitHub Actions
1. Put this project in a GitHub repository (keep `.github/workflows/repo-health.yml` and `repos.txt`).
2. List the repos to watch in `repos.txt`.
3. Optional: add an `ANTHROPIC_API_KEY` repository secret for Claude's verdicts.
4. The workflow builds and tests the project, then runs every Monday and can be started by hand from the Actions tab.
   The report appears in the run's summary, starting with what changed since the last run.
5. The run is marked failed (so GitHub emails you) only when something got worse: a repo became stale,
   newly failed (for example a typo in `repos.txt` or a private repo the token cannot see), or is new
   and stale or failing. Repos already known to be stale stay quiet, so a failed run always means news.
   The first run has no history, so it fails if anything is stale or failing; that is the baseline.

The history is passed from run to run as an artifact named `repo-health-history`, kept for 90 days.

Note: the built-in token allows only 1,000 GitHub API calls an hour, enough for about 150 repos, and
reads private repos only in the repository the workflow runs in. For more repos, or other private
repos, save a personal token as an Actions secret named `REPO_HEALTH_TOKEN`; the workflow uses it
instead of the built-in token (5,000 calls an hour).
