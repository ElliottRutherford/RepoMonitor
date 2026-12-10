# Ruby (Gemfile) — design

Approved by the user on 2026-12-10.

## Why
Ruby is the next common ecosystem after npm, Python, Maven/Gradle, Go and Rust that a team would point the tool
at: in the app, `--deps` and the GitHub Action.

## Facts that decide the design (checked 2026-12-10)
- `https://rubygems.org/api/v1/gems/<name>.json` gives `source_code_uri` and `homepage_uri` (also under
  `metadata`); 404 "This rubygem could not be found." for an unknown gem.
- Links can point inside a repo: `github.com/rails/rails/tree/v8.1.4.1`, `github.com/rspec/rspec/blob/…/rspec-core`.
- RubyGems' published limit (guides.rubygems.org/rubygems-org-rate-limits): API and website **10 requests per second**
  per IP.

## Approaches
- **RubyGems API, paced to 10 requests per second (chosen; the one sensible way).** ~4 s for 40 gems.
- Bundler's compact index has no source links; Gemfile.lock has none either. Running Ruby/Bundler is out: nothing
  in the user's project runs.

## Reading a Gemfile (`RubyFiles.parse`) — text only, never run
- `gem "name"[, "version"…][, key: value…]` with ' or " quotes; parentheses `gem("x")` too. Spec = the first version
  string, or "".
- Groups: `group :development, :test do … end` (also `group(:test) do`, string names) and an inline `group: :test` /
  `groups: [:development, :test]`. Dev unless every group is `:default` or `:production`.
- `github: "o/r"` → repo o/r, no lookup (spec = `https://github.com/o/r`). `git: "<github url>"` same; other git
  hosts and `path:` → not checked (`NpmRegistry.NON_REGISTRY`).
- `source "https://…" do … end` block: gems inside → not checked, "not on rubygems.org (source <url>)". Also an
  inline `source: "…"` option.
- `gemspec` → not checked, as an Unmapped entry named `gemspec` with reason "gemspec: dependencies are in the
  .gemspec file, which is code". Lines a text reader can't follow (variables in names, `eval_gemfile`, `if`) are
  skipped; `end` closes the innermost block that opened with `do` (`if`/`unless`/`platforms … do` are blocks too,
  their gems kept with the outer group).
- Not read: Gemfile.lock, gems.rb, `*.gemspec`.
- Ecosystem `"rubygems"`, noun "gem(s)"; names compared lower case.

## Finding the repo (`RubyGems.resolve`)
- `source_code_uri`, then `homepage_uri`, then the same two under `metadata`, then `bug_tracker_uri`: the first
  GitHub one wins (`NpmRegistry.repoFromUrl` trims `/tree/…`, `/blob/…`). None: "repository not on GitHub: <host of
  the first link>" or "no repository listed". 404: "not found on RubyGems". Other failure: "RubyGems error: …" (a
  lookup error: fails CI).
- Same user agent as crates.io. Requests paced at least 100 ms apart across threads, sharing the pacing code with
  crates.io (extracted, not copied).

## Everything else
`Dependencies.read` accepts a file named `Gemfile` (case-insensitive); the error message, CLI help, app file
filter and tooltip, `action.yml` and README list it.
