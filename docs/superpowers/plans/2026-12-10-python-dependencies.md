# Python Dependencies Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Map Python dependencies (requirements*.txt, pyproject.toml) to GitHub repos through PyPI.

**Architecture:**
- A new `PythonFiles` class turns file text into `Dependencies.Parsed("pypi", …)`.
- A new `PyPI` class resolves one dependency, the same way `MavenCentral` does.
- `Dependencies.read` and `lookUp` dispatch to them.

**Tech Stack:** Java 21, JDK HttpClient, the project's own `Json`, JUnit 6, `com.sun.net.httpserver` for fakes.

**Spec:** docs/superpowers/specs/2026-12-10-python-dependencies-design.md

## Global Constraints
- Nothing in the user's project runs. No new library dependency.
- Ecosystem string `"pypi"`. `Dependencies.noun("pypi", n)` gives "package"/"packages".
- Exact reasons:
  - `not found on PyPI`
  - `no repository listed`
  - `repository not on GitHub: <host>`
  - `PyPI error: <status or message>`
  - `local or non-registry dependency` (reuse `NpmRegistry.NON_REGISTRY`)
  - `included file, not read (load it on its own)`
- Base URL `https://pypi.org`; request `base + "/pypi/" + normalized + "/json"`.

## Review Focus
1. A requirements line with extras, markers and hashes (`requests[socks]>=2 ; python_version<"3.12" --hash=sha256:ab`) gives `requests`. *(Task 1 test)*
2. A multi-line `dependencies = [` array with a trailing comma and comments. *(Task 2 test)*
3. `github.com/sponsors/x` listed before the real Source link is ignored. *(Task 3 test)*
4. `Flask_Login` and `flask.login` both ask PyPI for `flask-login`. *(Task 3 test)*
5. A Poetry `path = "../lib"` dependency is listed as not read, not dropped. *(Task 2 test)*

---

### Task 1: requirements*.txt

**Files:** Create `src/repomonitor/PythonFiles.java`, `test/repomonitor/PythonFilesTest.java`.

**Interfaces:**
- Produces: `static Parsed requirements(String text, boolean dev)`, `static String normalize(String name)`.
- Produces: package-private `static void pep508(String entry, boolean dev, List<Dependency> deps, List<Unmapped> unread)`, which Task 2 reuses.
- A URL dependency is `Dependency(name, url, dev)`; its name comes from `#egg=`, the part before ` @ `, or the last path segment of the URL.

- [ ] Tests:
  - `requirementsBasics`: names, extras, versions, markers, `--hash`, comments, and `\` continuation.
  - `requirementsUrlsAndPaths`: git+GitHub gives a dep with a URL spec; `.` and `./x` are unread with NON_REGISTRY.
  - `requirementsIncludesAndOptions`: `-r x.txt` is unread with the include reason; `-i …` is skipped.
  - `requirementsDevFlag`.
  - `normalizeLikePyPI`.
- [ ] Run, watch fail. Implement. Run, pass. Commit "Read Python requirements files".

### Task 2: pyproject.toml

**Files:** Modify `PythonFiles.java`, `PythonFilesTest.java`.

**Interfaces:** Produces `static Parsed pyproject(String text)`.

- [ ] Tests:
  - `pyprojectPep621`: dependencies; optional groups, dev or not by name; multi-line array with comments.
  - `pyprojectDependencyGroups`: all dev, include-group skipped.
  - `pyprojectPoetry`: python skipped, string and table forms, `git` URL, `path` unread, the dev-dependencies section and the group sections.
- [ ] Run, watch fail. Implement a line scanner: section header, `key = value`, with arrays that may span lines (join until the brackets balance outside strings). Run, pass. Commit "Read pyproject.toml dependencies".

### Task 3: PyPI lookup

**Files:** Create `src/repomonitor/PyPI.java`, `test/repomonitor/PyPITest.java`.

**Interfaces:** `PyPI()`, `PyPI(String base)`, `Resolution resolve(Dependency d)`.
- A spec containing `://` resolves locally: `NpmRegistry.repoFromUrl`, else NON_REGISTRY.

- [ ] Tests:
  - `labelledSourceFirst`;
  - `skipsNonRepoGitHubLinks`;
  - `anyGitHubLinkThenHomepage`;
  - `normalizesTheName` (the fake server records paths);
  - `reasons` (404, no links, a non-GitHub host, a 500, offline);
  - `urlSpecNeedsNoLookup`.
- [ ] Run, watch fail. Implement. Run, pass. Commit "Map Python packages to GitHub repos via PyPI".

### Task 4: Wiring

**Files:** Modify `Dependencies.java`, `App.java` (the file filter and the tooltip), `README.md`, `DependenciesTest.java`.

- [ ] Tests:
  - `dispatchesPython`: `requirements-dev.txt` gives all-dev pypi deps; `pyproject.toml` gives pypi.
  - Update the unsupported-name message test.
  - The new message is "Not a supported build file (use package.json, requirements.txt, pyproject.toml, pom.xml, build.gradle(.kts) or libs.versions.toml)".
- [ ] Implement:
  - `read` matches `requirements*.txt` and `pyproject.toml`;
  - `lookUp` picks PyPI for "pypi";
  - `noun` gives packages for pypi too;
  - add the App file filters;
  - update the README section.
- [ ] Hand check with `--deps` on a small requirements.txt against real PyPI. Commit "Load Python dependencies".
