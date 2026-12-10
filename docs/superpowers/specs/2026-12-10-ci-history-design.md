# Remember results between CI runs — design

Status: awaiting the user's approval.

## Why
A scheduled run (say weekly on main) with `fail-on: any` fails every week for the same old stale dependency,
so people learn to ignore it. The user wants scheduled runs to **fail only on news**: a dependency whose repo
newly went stale or newly can't be checked. The CLI can already do this (`--history DIR`, `--fail-on changes`,
History's "Newly stale" / "Recovered" / "New error"); the action forgets everything between runs, and the Markdown
report doesn't show changes.

## Approaches
- **Attach the history to each run (chosen by the user).** Each saving run uploads its history folder as a run
  artifact; the next run downloads the newest one through the API. Nothing added to the repo; kept 90 days by
  default; needs `actions: read`.
- A history branch committed by each run: kept forever, but needs `contents: write`, adds commits, and branch
  protection can block it.
- GitHub's cache: dropped. Caches unused for 7 days are deleted, so a weekly schedule would sometimes forget.

## What changes
- **Action input `fail-on` gains `changes`** (opt-in; existing workflows behave exactly as now):
  - on a pull request: same as `new` (fail only on dependencies the PR adds); history is neither read nor saved;
  - otherwise: read the history, run with `--history DIR --fail-on changes`, and save the history again.
- **Where history lives:** an artifact named `repo-health-history-<deps path, / and \ as _>`. Before the check, the
  newest unexpired artifact of that name in the repo is found with `gh api repos/<repo>/actions/artifacts?name=…`
  and unzipped into `$RUNNER_TEMP/rhm-history`. After the check it is uploaded again with
  `actions/upload-artifact`, **only on runs of the default branch** (so a feature-branch run can't rewrite it).
- **When there's no history** (first run, expired, or the token can't read artifacts): a warning in the log says
  why (naming `permissions: actions: read` when the API refuses), and the run counts as a first run: stale or
  failing repos fail it, exactly like `any`. From the next run on, only news fails.
- **Registry lookup errors still fail the run** under `changes`, as under `any` and `new` (an outage means the check
  didn't happen). (Today `--fail-on changes` ignores them; fixed here.)
- **Markdown report** gets a "What changed since the last run" section when history was used: newly stale, new
  errors and recovered repos, each with its dependencies. First run: one line saying changes show from the next run.
  No section when nothing changed beyond "no changes since <date>".
- README: the scheduled-workflow example uses `fail-on: changes` and `permissions: actions: read`.

## Not included
History for pull request runs; sharing history between different build files; a history branch; changing what
`new` or `any` mean.
