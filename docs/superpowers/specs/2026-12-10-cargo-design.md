# Cargo (Cargo.toml) — design

Approved by the user on 2026-12-10.

## Why
Repo Health Monitor checks the GitHub repos behind npm, Python, Maven, Gradle and Go dependencies. Rust is the
next common ecosystem a team would point it at, in the app, on the command line and in the GitHub Action.

## Facts that decide the design (checked 2026-12-10)
- `https://crates.io/api/v1/crates/<name>` gives `crate.repository` and `crate.homepage`; 404 for an unknown crate.
- crates.io's Data Access Policy (crates.io/data-access) allows the API at **at most 1 request per second**, with
  **a user agent that identifies the application**, ideally with a way to contact its maker. No user agent: 403.
- The sparse index (index.crates.io, no rate limit) has no repository field (`name, vers, deps, cksum, features,
  yanked, …`). The database dump has it but is a daily 1 GB+ download.

## Approaches
- **crates.io API, paced to 1 request per second (chosen; the only sensible one).** ~1 s per crate: a 40-crate
  project spends ~40 s looking up; the existing progress bar shows it.
- Sparse index: no repository links. Database dump: far too large for a desktop app or a CI step.

## Reading Cargo.toml (`CargoFiles.parse`)
- Sections: `[dependencies]`, `[dev-dependencies]`, `[build-dependencies]`, the same under
  `[target.<cfg>.…]`, and `[workspace.dependencies]`. Also the table form `[dependencies.<name>]` (and its
  dev/build/target/workspace variants), whose keys are read like an inline table.
- Dev and build dependencies are marked `(dev)` (neither ships in the built program).
- Entry forms: `name = "1.0"`; `name = { version = …, package = …, git = …, path = …, registry = …,
  workspace = true, … }`.
  - `package = "real"`: the crate is looked up as `real`.
  - `git = "https://github.com/o/r"`: maps to `o/r` without a lookup; any other git host: not checked
    ("local or non-registry dependency", as for Python).
  - `path = …`: not checked ("local or non-registry dependency").
  - `registry = "x"`: not checked ("not on crates.io (registry x)").
  - `workspace = true`: looked up by name (the name is all a lookup needs).
- Reuses the TOML line helpers in `PythonFiles` (made package-private). Not read: `Cargo.lock`, workspace
  members' own Cargo.toml files (load each on its own), `[patch]` / `[replace]`.
- Ecosystem `"cargo"`, noun "crate(s)"; names compared as written, lower case (crates.io treats `-` and `_` as
  the same name, so compare with `_` turned into `-`).

## Finding the repo (`CratesIo.resolve`)
- `crate.repository` if it is a GitHub URL; else `crate.homepage` if GitHub; else "repository not on GitHub:
  <host>" or "no repository listed". 404: "not found on crates.io". Network failure or another status:
  "crates.io error: …" (counts as a lookup error, so an outage fails CI).
- User agent: `repo-health-monitor (https://github.com/ElliottRutherford/RepoMonitor)`.
- Pacing: requests start at least 1 s apart across all lookup threads of the process.

## Everything else
`Dependencies.read` accepts `Cargo.toml` (file name matched case-insensitively, as for the others); error
message, CLI help, app file filter and tooltip, `action.yml` description and README list it.
