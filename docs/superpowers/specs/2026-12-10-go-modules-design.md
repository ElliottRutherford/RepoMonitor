# Go modules (go.mod) — design

Approach A (look up non-GitHub module paths) chosen by the user on 2026-12-10. Design awaiting approval.

## Why
Repo Health Monitor checks the GitHub repos behind npm, Python, Maven and Gradle dependencies. Go is the next
cheapest ecosystem: most module paths already name their GitHub repo. Supporting it widens who can use the app
and the GitHub Action.

## Goals
- `go.mod` works everywhere the other build files do: Load dependencies… in the app, `--deps` on the command
  line, `--deps-baseline` / `fail-on: new` in the action.
- Every direct dependency whose code lives on GitHub gets checked, including ones published under their own
  domain (`golang.org/x/net`, `go.uber.org/zap`, `gopkg.in/yaml.v3`, `k8s.io/client-go`).

## Non-goals
- `// indirect` requirements (go.mod lists every transitive module since Go 1.17): skipped, like the
  transitive dependencies of other ecosystems. Not listed as "not checked" either: there can be hundreds.
- `go.sum`, `go.work`, vendored code, private module proxies, `GOPRIVATE`.
- Running `go` or anything in the project: go.mod is read as text, like every other build file.

## Approaches
- **A. Look up non-GitHub paths the way `go get` does (chosen).** Fetch `https://<module>?go-get=1` and read
  its `go-import` / `go-source` tags. One request per non-GitHub module; follows each domain's own answer.
- B. Skip non-GitHub paths: simplest, but drops the most important modules of a typical project.
- C. A built-in table of known domains: no network, but goes stale and misses smaller domains.
- Considered and dropped: proxy.golang.org's `@latest` answer has an `Origin.URL`, but only for versions the
  proxy fetched recently, and it adds a second service to depend on.

## Reading go.mod (`GoModules.parse`)
- `require path version` lines and `require ( … )` blocks. `// indirect` lines are skipped; other `//`
  comments are ignored.
- `replace old => ./local` (a folder): the dependency is listed as not checked ("replaced by a local folder").
  `replace old => other/module version`: the replacement module is checked instead (it is the code that ships).
- `module`, `go`, `toolchain`, `exclude`, `retract`, `tool`, `godebug` lines are ignored.
- Ecosystem `"go"`; the noun is "module(s)". No dev dependencies in Go.

## Finding the repo (`GoModules.resolve`)
1. `github.com/owner/repo[/anything]` → `owner/repo`, no network (subfolders and `/v2`-style suffixes dropped).
2. Otherwise `GET https://<module path>?go-get=1` (HTTPS only, short timeout, answer capped in size):
   - Read every `<meta name="go-import" content="prefix vcs url">` and `go-source` tag. Tags may span lines
     and attributes may come in either order (k8s.io does both).
   - Use the tag whose prefix the module path starts with (longest prefix wins).
   - A GitHub URL in `go-import` → that repo (`google.golang.org/grpc` → `grpc/grpc-go`).
   - Else a GitHub URL in that prefix's `go-source` (`gopkg.in/yaml.v3` → `go-yaml/yaml`).
   - Else `https://go.googlesource.com/<name>` → `golang/<name>`, its official GitHub mirror (`golang.org/x/*`),
     which carries every commit; the mirror's merged pull requests are always empty, commits count.
   - Else not mapped: "repository not on GitHub: <host>". No tag: "no go-import tag at <host>".
   - Network failure or a non-200 answer: "Go lookup error: …", so a registry outage fails the run like the
     other ecosystems (`Dependencies.lookupFailed`).
3. Modules sharing a prefix are looked up once per run (cache by prefix).

## Everything else
- `Dependencies.read` accepts `go.mod`; error message and README list it; the app's file filter adds it;
  `action.yml`'s `deps` description lists it.
- No change to the table, report, baseline or action logic: they work on any ecosystem.

## Left to the builder
Class layout, the HTML tag regex, timeouts, and test fixtures (recorded answers from the domains above, served
by the same local test server the PyPI and Maven tests use).
