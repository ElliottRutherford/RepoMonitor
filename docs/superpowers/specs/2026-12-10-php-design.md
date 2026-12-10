# PHP (composer.json) — design

Approved by the user on 2026-12-10.

## Why
PHP is the next common ecosystem a team would point the tool at, in the app, `--deps` and the GitHub Action.

## Facts that decide the design (checked 2026-12-10)
- Packagist's static files `https://repo.packagist.org/p2/<vendor>/<name>.json` (8–80 KB) list versions, newest
  first, under `packages.<name>[]`, each with `source.url` (`https://github.com/Seldaek/monolog.git`),
  `support.source` and `homepage`. Unknown package: 404. The dynamic API (`packagist.org/packages/…json`) is up to
  7.9 MB and Packagist asks clients to prefer the static files.
- Packagist's rules (packagist.org/apidoc): send a User-Agent; at most 10 concurrent requests. No per-second limit.

## Approaches
- **Static p2 files, no pacing (chosen).** `Dependencies.map` already runs 8 lookups at a time, under the limit of 10.
- The dynamic API: same answer, 100× the bytes. Reading `composer.lock`: no source links needed there, but the
  tool reads manifests, not lock files, everywhere else.

## Reading composer.json (`PhpFiles.parse`)
- `require` → deps; `require-dev` → dev deps. Spec = the version constraint string.
- Skipped, not listed: platform entries `php`, `php-64bit`, `hhvm`, `ext-*`, `lib-*`, `composer`,
  `composer-plugin-api`, `composer-runtime-api` (they aren't packages).
- `"repositories"` containing `{"packagist.org": false}` (object or list form) → every package listed as not checked,
  reason `"Packagist is turned off in composer.json"`. Other custom repositories can't be matched to names: their
  packages are still looked up on Packagist; the README says so.
- Invalid JSON → the same "could not read" error path the other readers use (Json.parse throws).
- Ecosystem `"packagist"`, noun "package(s)"; names compared lower case (Composer names are lower case).

## Finding the repo (`Packagist.resolve`)
- GET `<base>/p2/<name>.json` with `CratesIo.USER_AGENT`, 20 s timeout. First version's `source.url`, then
  `support.source`, then `homepage`: first GitHub one wins (`PythonFiles.gitHubRepo`, which trims `.git` and `/tree/…`).
- None on GitHub: "repository not on GitHub: <host of source.url>" or "no repository listed".
- 404: "not found on Packagist". Other failures: "Packagist error: …" (a lookup error, fails CI).
- A name without exactly one `/` is not requested: "not found on Packagist".

## Everything else
`Dependencies.read` accepts `composer.json`; the unsupported-file message, CLI help, app filter and tooltip,
`action.yml` and README list it. The README's outage line names Packagist.
