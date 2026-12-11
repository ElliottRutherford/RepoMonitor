# Dart and Flutter (pubspec.yaml) support: design

Approved by the user on 2026-12-10.

## Intent
Dart and Flutter projects get the same check as Ruby, PHP and .NET: read the build file, find each package's GitHub
repo, then judge its upkeep. Part of growing Repo Health Monitor into a portfolio piece and a team tool.

## Goals
- Read `pubspec.yaml`: `dependencies`, and `dev_dependencies` marked dev. `dependency_overrides` is ignored (it only
  changes versions of packages already listed).
- Entry forms: plain version (`http: ^1.2.0`), quoted version, empty (`http:` or `http: any`), nested block,
  inline map (`{ git: ..., version: ... }`).
- `sdk:` entries (`flutter`, `flutter_test`, `flutter_localizations`) are part of the SDK: skipped, like PHP's `php`.
- `git:` (string or a block with `url:`): a GitHub URL is used directly as the spec; any other git host goes to
  unread with `NpmRegistry.NON_REGISTRY`. `path:` goes to unread with the same reason.
- `hosted:` on a server other than pub.dev (string, or a block with `url:`): unread with
  "not on pub.dev (hosted at <host>)". `hosted: https://pub.dev` (or pub.dartlang.org) is pub.dev.
- New `PubDev` source: `GET https://pub.dev/api/packages/<name>`; the newest version's pubspec links are tried in
  order `repository`, `homepage`, `issue_tracker`. Reasons: "not found on pub.dev", "pub.dev error: ...",
  `NpmRegistry.notOnGitHub(first link)`, "no repository listed". Only string links count.
- Ecosystem `pub`; noun package/packages. Dispatch for files named `pubspec.yaml` (any case).
- App file chooser, command-line help, action.yml, README (a **Dart/Flutter:** bullet, registry and reason lists),
  self-test sample `.github/samples/dart/pubspec.yaml` expecting dart-lang/http, rrousselGit/provider, felangel/bloc.
- Release 1.4.0 afterwards (separate request step).

## Non-goals
- No YAML library: a small line reader for the two sections. Anchors, aliases, multi-document files and flow
  sequences are not supported.
- `pubspec.lock`, pub workspaces (`workspace:` members) and `dependency_overrides` are not read.
- No pacing: pub.dev has no published per-client limit; lookups already run 8 at a time.

## Anti-goals
- A dependency silently dropped or mislabelled dev because of a YAML form the reader misunderstood. When a section's
  entry can't be read, it goes to unread with a reason rather than vanishing.
- A failure that fails CI for a whole project because of one odd entry.

## Approach (chosen)
1. Line reader in a new `DartFiles` (chosen): matches the project's other hand-written readers (Gemfile, TOML);
   no new dependency.
2. SnakeYAML: full YAML, but a new library for two sections, and it accepts tags that can build objects unless
   configured carefully. Rejected.

## Left to the builder
Exact handling of comments, tabs and indentation widths, as long as the review-focus cases below pass.
