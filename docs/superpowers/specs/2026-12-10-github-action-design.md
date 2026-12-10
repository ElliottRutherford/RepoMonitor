# GitHub Action for dependency health — design

## Why
- Repo Health Monitor should become something a team runs on its own codebase without remembering to.
- Today the only automation is this repo's own weekly workflow, which watches `repos.txt`.
- A team needs it in **their** repo, on **their** build file, with results where they already look: the run
  summary and the pull request.
- It is also the clearest thing to show an employer: a pull request where a bot flags an abandoned
  dependency.

## Approaches
- **A. Reusable composite action in this repo (chosen).** A team writes `uses: ElliottRutherford/RepoMonitor@v1`.
  This is the standard way to share a CI tool. It needs the repo to be public, or the callers to be the
  owner's own private repos with Actions access allowed.
- B. Copy-in workflow that downloads a released jar: more for each team to maintain, same visibility need.
- C. Extend this repo's own workflow to fetch other repos' build files: easiest, but no PR comments, and not
  something a team runs.

## How a team uses it
```yaml
name: Dependency health
on:
  pull_request:
    paths: ["pom.xml"]          # their build file
  schedule:
    - cron: "0 13 * * 1"
permissions:
  contents: read
  pull-requests: write          # for the PR comment; without it only the summary is written
jobs:
  deps:
    runs-on: ubuntu-latest
    steps:
      - uses: actions/checkout@v7
        with: { fetch-depth: 0 }  # so the action can read the base branch's build file
      - uses: ElliottRutherford/RepoMonitor@v1
        with:
          deps: pom.xml
```

## Inputs
- `deps` (required): the build file, relative to the repo root. One file per step; add a step per file.
- `months` (default 6): the same staleness window as the CLI.
- `fail-on` (default `new`): `new` | `any` | `never`.
  - `new`: on a pull request, fail only if a dependency the PR **adds** comes from a repo that is stale or
    can't be checked. On other events it behaves like `any`.
  - `any`: fail if any dependency's repo is stale or can't be checked.
  - `never`: report only.
- `github-token` (default `${{ github.token }}`): used for GitHub API reads and the PR comment.
- `anthropic-api-key` (optional): turns on Claude's verdicts; without it `--no-ai`.

## What it does
1. Sets up Java 21 and builds the tool from the action's own checkout (`$GITHUB_ACTION_PATH`) with
   `installDist`, skipping tests.
2. On `pull_request`, writes the base branch's version of the build file to a temp file (`git show`). If
   the file is new in this PR, the baseline is empty.
3. Runs `repomonitor.Main --deps FILE [--deps-baseline BASE] --format markdown --fail-on … [--no-ai]`.
4. Writes the Markdown to `$GITHUB_STEP_SUMMARY`.
5. On `pull_request`, creates or updates one comment marked `<!-- repo-health-monitor:<deps path> -->`
   through `gh api`. If posting fails (a fork PR or a missing permission), it prints a warning; the run's
   result is unchanged.
6. Exits with the tool's status.

Nothing from the team's project runs: build files are only read, as everywhere else in this tool.

## CLI additions (usable outside Actions too)
- `--format text|markdown` (default text).
  - Markdown gives a heading, a one-line verdict, a table (status, repository, dependency, last upkeep,
    note: the AI verdict or the active fork), the list of dependencies that couldn't be mapped, and a
    footer naming the tool.
  - Stale rows come first. With a baseline, dependencies new in this PR are marked **new** and listed first.
- `--deps-baseline FILE`: an earlier version of the `--deps` file, of the same kind.
  - A dependency counts as new if its name (normalized as each ecosystem does) isn't in the baseline.
  - Unreadable baseline: warning, and everything counts as new.
- `--fail-on new`: exit 1 only if a new dependency's repo is stale or failed. It needs `--deps-baseline`;
  without it, it behaves like `any`.
- Progress keeps going to stderr, so stdout is only the report.

## In this repo
- `action.yml` at the root.
- `.github/workflows/action-self-test.yml` runs the action (`uses: ./`) on this repo's own
  `build.gradle.kts` for pull requests that change it, and by hand. It is the live demo.
- README: a new section "Use it in your repo's CI", with the snippet, inputs, permissions, the
  public/private note, and fork PR limits.
- Release: the snippet says `@v1`. Creating and pushing that tag is a separate step, done when the owner
  agrees.

## Non-goals
- History between scheduled runs. The existing `repos.txt` workflow already does this with artifacts. The
  action reports the current state; `fail-on: new` covers PRs.
- Several build files in one step.
- Publishing to the GitHub Marketplace.

## Left to the builder
- Exact Markdown table wording, and how the composite steps are split.
- Tests: Main's Markdown output, baseline comparison and `--fail-on new` are unit-tested in Java. The
  action's shell is checked by the self-test workflow after push; it can't run locally.
