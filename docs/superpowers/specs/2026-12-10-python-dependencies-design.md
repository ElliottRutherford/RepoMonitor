# Python dependencies — design

Approved by the user on 2026-12-10. Pipfile support is a later step.

## Why
Repo Health Monitor already checks the GitHub repos behind npm, Maven and Gradle dependencies. Python projects
are the next most common kind a team would point it at.

## What it reads (as text, nothing runs)
- `requirements*.txt` (`requirements.txt`, `requirements-dev.txt`, …). If the file name contains `dev` or
  `test`, every entry is dev (test-only).
  - Each line gives a PEP 508 name. Extras (`[x]`), versions, `;` markers, trailing `--hash` and `#` comments
    are dropped, and `\` continuations are joined.
  - A line that is a URL (`git+https://github.com/o/r@v1#egg=pkg`, `-e git+…`, `pkg @ git+…`) maps to its repo
    directly when it is on GitHub. Otherwise the reason is `local or non-registry dependency`, the same as
    local paths (`.`, `./pkg`, `file:`).
  - `-r`/`-c` includes are listed as not read: `included file, not read (load it on its own)`.
  - Other option lines (`-i`, `--index-url`, `--find-links`, …) are configuration, not dependencies, and are
    skipped.
- `pyproject.toml`:
  - `[project] dependencies`;
  - `[project.optional-dependencies]` (dev when the group is dev, test, tests, testing, lint, docs, doc or
    typing);
  - `[dependency-groups]` (always dev; `{include-group = …}` entries are skipped);
  - Poetry `[tool.poetry.dependencies]` (not `python`) with `git = "…"` and `path = "…"` tables;
  - Poetry `[tool.poetry.dev-dependencies]` and `[tool.poetry.group.<name>.dependencies]` (dev unless the
    group is `main`).
- Not supported: `setup.py` (it is code), `Pipfile` (later).

## Lookup
- Uses `GET https://pypi.org/pypi/<name>/json`, with names normalized as PyPI does (lower case, runs of
  `-_.` become `-`).
- The repo is taken from `info.project_urls`, in this order:
  1. a link whose label contains source, repository or code, or is github;
  2. any other github.com link;
  3. `info.home_page`.
- github.com links whose owner is not a user or org (sponsors, orgs, marketplace, apps, features, topics,
  settings, login, about, collections) are ignored.
- Reasons when there is no repo: `not found on PyPI`, `no repository listed`, `repository not on GitHub: <host>`
  (the first link's host), `PyPI error: <status or message>`.
- Only package names are sent to PyPI.

## Everywhere else
- Ecosystem `pypi`, noun "packages". Works through `--deps`, **Load dependencies…** (file filter gains
  `requirements*.txt` and `pyproject.toml`), and the README section.
- No new library dependency: TOML is read as text.

## Approaches
- **Text parsing with no TOML library (chosen):** matches how Gradle catalogs are read and keeps the
  dependency list short.
- A TOML library would read every TOML shape, but it adds a dependency for four table kinds.
- Running pip to resolve the dependencies was rejected: it runs project code, which is an anti-goal.
