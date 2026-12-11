# Deprecation and vulnerability warnings: design

Approved by the user on 2026-12-11 (vulnerability approach C).

## Intent
A dependency report today says whether a package's repo is maintained. It should also say when the package's author
has deprecated it (with the suggested replacement) and when it has known security vulnerabilities, so a finding reads
"abandoned and vulnerable" rather than only "quiet". Part of making Repo Health Monitor a portfolio piece and a team
tool; deprecation and vulnerabilities are the findings teams act on.

## Goals
1. **Deprecation** from registry pages the lookups already fetch (no extra requests):
   - npm: the `/latest` document's `deprecated` string → `deprecated: <message>`.
   - pub.dev: `isDiscontinued: true` → `discontinued`, plus `; use <replacedBy> instead` when `replacedBy` is set.
   - Packagist: newest version's `abandoned`: `true` → `abandoned`; a string → `abandoned: use <string> instead`.
   - Maven Central: the newest POM's `distributionManagement/relocation` → `moved to <groupId>:<artifactId>`
     (missing parts default to the current coordinates; a relocation that names nothing new is ignored).
   - PyPI, crates.io, RubyGems, NuGet, Go: none.
2. **Newest version** recorded by each registry lookup, from data already fetched:
   npm `version` of `/latest`; PyPI `info.version`; Maven the version of the newest POM it reads; crates.io the
   version it already chooses (`max_stable_version`, else `max_version`); RubyGems `version`; Packagist newest entry's
   `version`; NuGet the version it already chooses; pub.dev `latest.version`; Go: none.
3. **Vulnerabilities** from OSV.dev (`POST https://api.osv.dev/v1/querybatch`, body
   `{"queries":[{"package":{"name":N,"ecosystem":E},"version":V}, ...]}`, answer `{"results":[{"vulns":[{"id":...}]}, ...]}`
   in query order, `{}` for none). One batch after all lookups (split into batches of 1000 queries, OSV's limit).
   Two kinds of query per package:
   - **pinned**: when the build file pins an exact version (rules below) → `N known vulnerabilities in pinned V: ID, ID…`
   - **newest**: when a newest version is known → `N vulnerabilities unfixed in the newest release V: ID, ID…`
   If both are asked and the pinned version equals the newest, only the pinned warning is shown.
   OSV ecosystems: npm→`npm`, pypi→`PyPI`, maven→`Maven` (name `group:artifact`), go→`Go`, cargo→`crates.io`,
   rubygems→`RubyGems`, packagist→`Packagist`, nuget→`NuGet`, pub→`Pub`.
4. **Exactly pinned** (from `Dependency.spec`): Maven/Gradle and NuGet a plain version (no `[`, `(`, `,`, `$`, `+`);
   Go always (go.mod versions are exact); Python `==V` (not `===` or wildcards `*`); npm, Composer and Dart a bare
   version `\d+(\.\d+)*` with optional `-pre`/`+build` and an optional leading `v` for Composer only;
   Cargo `=V`; Ruby `= V` or a bare version. Everything else is a range and gets only the newest-release check.
5. **Showing it**: a "Warnings" column in the desktop table; in the CLI text report a `warning:` line under the row;
   in Markdown a Warnings column, each vulnerability ID linked to `https://osv.dev/vulnerability/<ID>`. Packages that
   couldn't be mapped to a repo show their warnings in the "couldn't check" list too. Warnings of several packages from
   one repo are listed per package (`name: warning`).
6. **OSV failure**: unreachable, non-200 or unreadable answer → one line "vulnerability check failed: <why>" in the
   report; the run otherwise continues and its exit code is unchanged.
7. README: the new column, the sources, osv.dev in the list of places dependency names go; self-test gains a sample
   whose check expects a warning (an npm package pinned to a version with a known vulnerability, e.g. lodash 4.17.15,
   and `request` for deprecation).

## Non-goals
- No new `fail-on` value; warnings never change the exit code.
- No switch to turn the checks off (names already go to public registries).
- NuGet and Go deprecation (an extra request per package), Go's newest version, severity scores, lock files.

## Anti-goals
- A warning that might not apply to the user's install (no lowest-version-of-range guessing).
- A failed OSV request breaking or slowing down the run noticeably (one timeout, 20 s, not one per package).
- Losing any existing report content or changing existing exit codes.

## Approaches
- A. Exact versions only: accurate but npm/Dart/Ruby get almost nothing.
- B. Lowest version of the range: everything covered, but false alarms that train people to ignore the tool.
- **C (chosen): A plus "unfixed in the newest release"**: nothing reported that might not apply, and the newest-release
  check pairs with staleness.

## Left to the builder
How Resolution/Mapping carry the new data, how the OSV client is structured and tested (a fake server, as the
registry tests do), and how Packagist's `v`-prefixed versions are sent to OSV (check with a real query).

## Settled after the builder check (Claude's calls, user not asked: none changes what was approved)
- **History:** each saved entry gains an optional `warnings` string, so the desktop table shows warnings after a
  restart; older history files (no field) read as no warnings. Warnings are not part of change detection: "newly
  vulnerable" is not a change, and `fail-on: changes` is unchanged.
- **Self-test:** a new sample `.github/samples/warnings/package.json` (`lodash` pinned `4.17.15`, `request`) whose
  check expects the repos lodash/lodash and request/request, a `GHSA-` ID and the word `deprecated`. The existing
  samples are unchanged. The OSV failure line never contains "error: ", so an OSV outage fails only this sample's job.
- **Desktop timing:** OSV runs at "Load dependencies", in the same background task as the lookups, after them; the
  warnings are kept with the loaded mapping and shown in the Warnings column when Check fills rows (hand-typed repos
  have none). Unmapped packages' warnings appear in the load summary dialog.
- **Data flow:** `Resolution` gains `latest` and `deprecated`; `Mapping` gains per-package warnings and an optional
  check-failure note. Tests that compared whole `Resolution` values compare the repo or reason instead.
