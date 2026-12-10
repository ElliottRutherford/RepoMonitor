# Go Modules Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Read `go.mod` and check the GitHub repos behind its direct dependencies, everywhere the other build files work.

**Architecture:** One new class, `GoModules`, like `PyPI`: a static `parse(text)` that returns `Dependencies.Parsed("go", …)`, and an instance `resolve(Dependency)` that maps a module path to a repo, with `github.com/…` paths resolved locally and others through the `go-import` / `go-source` tags at `https://<path>?go-get=1`. `Dependencies.read` and `lookUp` dispatch to it; nothing downstream changes.

**Tech Stack:** Java 21, `java.net.http.HttpClient`, JUnit 5, `com.sun.net.httpserver.HttpServer` for the fake domains (as in `PyPITest`).

**Spec:** `docs/superpowers/specs/2026-12-10-go-modules-design.md`

## Global Constraints
- go.mod is read as text; nothing in the project runs.
- `// indirect` requirements are skipped and not listed as "not checked".
- Lookups: HTTPS only in production, short timeout, answer capped in size; a network failure or non-200 answer gives a reason containing `"Go lookup error: "` (so `Dependencies.lookupFailed` counts it).
- Unmapped reasons, verbatim: `"replaced by a local folder"`, `"repository not on GitHub: <host>"`, `"no go-import tag at <host>"`.
- Ecosystem `"go"`; noun `"module"` / `"modules"`.
- Test command for every task: `./gradlew.bat test` (suite is 140 tests before this plan).

## Review Focus
1. `cloud.google.com/go/storage` under the tag prefix `cloud.google.com/go`: the module path is longer than the prefix; it must still match (longest matching prefix wins).
2. A tag split over several lines with `content` before `name` (k8s.io's shape): must still be read.
3. `replace a v1.2.0 => b v1.3.0` (versions on both sides) and a block form `replace ( … )`: the replacement is checked for the right module.
4. A huge or hostile answer page: reading stops at the size cap; a redirect from HTTPS to HTTP is not followed.
5. Two modules under one prefix (`golang.org/x/net`, `golang.org/x/net/http2`-style or `go.opentelemetry.io/otel/...`): one request, both mapped.

---

### Task 1: Read go.mod

**Files:**
- Create: `src/repomonitor/GoModules.java`
- Modify: `src/repomonitor/Dependencies.java` (`read`, `noun`)
- Test: `test/repomonitor/GoModulesTest.java`, `test/repomonitor/DependenciesTest.java`

**Interfaces:**
- Produces: `static Dependencies.Parsed GoModules.parse(String text)`; `Dependencies.read(Path)` accepts a file named `go.mod`; `Dependencies.noun("go", n)` gives `"module"`/`"modules"`.
- Dependency fields: `name` = module path, `spec` = version (or the replacement's version), `dev` = false.

- [ ] **Step 1: Write the failing tests** in `GoModulesTest`:

```java
@Test void readsRequireLinesAndBlocks() {
    Dependencies.Parsed p = GoModules.parse("""
            module example.com/app

            go 1.22
            toolchain go1.22.3

            require github.com/spf13/cobra v1.8.0 // the CLI

            require (
            \tgolang.org/x/net v0.25.0
            \tgithub.com/pkg/errors v0.9.1 // indirect
            \t// a comment line
            \tgo.uber.org/zap v1.27.0
            )
            exclude golang.org/x/net v0.1.0
            retract v1.0.0
            """);
    assertEquals("go", p.ecosystem());
    assertEquals(List.of("github.com/spf13/cobra", "golang.org/x/net", "go.uber.org/zap"),
            p.deps().stream().map(Dependencies.Dependency::name).toList());
    assertEquals("v1.8.0", p.deps().get(0).spec());
    assertEquals(List.of(), p.unread());
}

@Test void replaceDirectives() {
    Dependencies.Parsed p = GoModules.parse("""
            module m
            require (
                github.com/a/old v1.0.0
                github.com/b/lib v1.2.0
                github.com/c/local v0.1.0
            )
            replace github.com/a/old => github.com/a/new v1.1.0
            replace (
                github.com/b/lib v1.2.0 => gitlab.com/b/fork v1.3.0
                github.com/c/local => ../local
            )
            """);
    assertEquals(List.of("github.com/a/new", "gitlab.com/b/fork"),
            p.deps().stream().map(Dependencies.Dependency::name).toList());
    assertEquals("v1.3.0", p.deps().get(1).spec());
    assertEquals(List.of("github.com/c/local: replaced by a local folder"),
            p.unread().stream().map(u -> u.dependency().name() + ": " + u.reason()).toList());
}
```

And in `DependenciesTest`: `read` of a temp file named `go.mod` returns ecosystem `"go"`; `noun("go", 1)` is `"module"`, `noun("go", 2)` is `"modules"`; the unsupported-file message contains `go.mod`.

- [ ] **Step 2: Run** `./gradlew.bat test` — Expected: compile failure (`GoModules` does not exist), then after a stub, assertion failures.

- [ ] **Step 3: Implement `GoModules.parse`**, add `"go.mod"` to `Dependencies.read`'s accepted names, switch and error message (`…, build.gradle(.kts), libs.versions.toml or go.mod`), and `"go"` to `noun`.
  A local replacement is one whose right side starts with `.` or `/` (Go's rule). A replace whose left side has a version applies only to that version; treat it as applying (the version in go.mod is the one that ships). Strip `//` comments before splitting into fields.

- [ ] **Step 4: Run** `./gradlew.bat test` — Expected: all pass.

- [ ] **Step 5: Commit** `git commit -m "Read go.mod"` (GoModules, Dependencies, both tests).

### Task 2: Find each module's GitHub repo

**Files:**
- Modify: `src/repomonitor/GoModules.java`, `src/repomonitor/Dependencies.java` (`lookUp`)
- Test: `test/repomonitor/GoModulesTest.java`

**Interfaces:**
- Consumes: Task 1's `GoModules`.
- Produces: `GoModules()` (production, prefix `"https://"`), package-private `GoModules(String urlPrefix)` (tests: `"http://127.0.0.1:<port>/"`), `Dependencies.Resolution resolve(Dependencies.Dependency d)`; requests go to `urlPrefix + modulePath + "?go-get=1"`. `Dependencies.lookUp` maps ecosystem `"go"` to `new GoModules()::resolve`.

- [ ] **Step 1: Write the failing tests**, with a fake server as in `PyPITest` (answers keyed by request path, e.g. `/golang.org/x/net`; `requested` list recorded):
  - `gitHubPathsNeedNoNetwork`: `github.com/spf13/cobra/v2` → `spf13/cobra`; `github.com/aws/aws-sdk-go-v2/service/s3` → `aws/aws-sdk-go-v2`; `requested` stays empty.
  - `goImportNamesGitHub`: page with `<meta name="go-import" content="google.golang.org/grpc git https://github.com/grpc/grpc-go">` → `grpc/grpc-go`.
  - `multiLineTagContentFirst` (Review Focus 2): `<meta\n  content="k8s.io/client-go\n   git https://github.com/kubernetes/client-go"\n  name="go-import">` → `kubernetes/client-go`.
  - `goSourceWhenImportIsNotGitHub`: gopkg.in's real shape (`go-import` → `https://gopkg.in/yaml.v3`; `go-source` content `gopkg.in/yaml.v3 _ https://github.com/go-yaml/yaml/tree/v3.0.1{/dir} …`) → `go-yaml/yaml`.
  - `googlesourceMirror`: `go-import` → `https://go.googlesource.com/net` → `golang/net`.
  - `longestPrefixWins` (Review Focus 1): page for `/cloud.google.com/go/storage` has two tags, prefixes `cloud.google.com/go` → `https://github.com/googleapis/google-cloud-go` and `cloud.google.com/go/storage` → `https://github.com/x/storage`; result `x/storage`. A second module `cloud.google.com/go/pubsub` whose page has only the `cloud.google.com/go` tag → `googleapis/google-cloud-go`.
  - `samePrefixLookedUpOnce` (Review Focus 5): resolving `go.opentelemetry.io/otel` and then `go.opentelemetry.io/otel/sdk`, where the first page's tag prefix is `go.opentelemetry.io/otel` → both `open-telemetry/opentelemetry-go`, and `requested` has one entry.
  - `notGitHubAndNoTag`: `go-import` → `https://gitlab.com/a/b` gives `Resolution.none("repository not on GitHub: gitlab.com")`; a page without tags gives `none("no go-import tag at example.com")`.
  - `errorsAreLookupErrors`: a 500 and an unreachable server both give a reason starting `"Go lookup error: "`, and `Dependencies.lookupFailed` is true for them.
  - `answerIsCapped` (Review Focus 4): a 3 MB page whose tag comes after the first 1 MB is not read (reason `no go-import tag at …`), and the test finishes quickly.

- [ ] **Step 2: Run** `./gradlew.bat test` — Expected: failures (no `resolve`).

- [ ] **Step 3: Implement `resolve`** and the `lookUp` case.
  - Tag reading: find each `<meta …>` (across lines), read its `name` and `content` attributes in any order; split `content` on whitespace. go-import: `prefix vcs url`; go-source: `prefix home dir file`, use the first field after the prefix that is a GitHub URL.
  - Pick tags whose prefix equals the module path or is a prefix followed by `/`; longest prefix wins.
  - Cache: a `ConcurrentHashMap<String, Resolution>` keyed by the chosen tag prefix; before requesting, check whether a cached prefix covers the module path (`map` resolves in parallel, so lookups may race; a duplicate request is acceptable).
  - Read at most 1 MB of the answer (`BodyHandlers.ofInputStream`, stop reading at the cap); timeouts 10 s connect, 20 s request; `Redirect.NORMAL` (never HTTPS → HTTP).
  - GitHub URL → repo through `NpmRegistry.repoFromUrl` (strips `.git`, rejects non-GitHub hosts).

- [ ] **Step 4: Run** `./gradlew.bat test` — Expected: all pass.

- [ ] **Step 5: Commit** `git commit -m "Find Go modules' GitHub repos through go-import tags"`.

### Task 3: App, action, README, and a real run

**Files:**
- Modify: `src/repomonitor/App.java:~813` (file filter), `action.yml` (`deps` description), `README.md` (supported files lists, a Go paragraph in "Check a project's dependencies").
- No new tests: the filter and docs are text. Use the HEAD-blob technique for `App.java` only if the user has uncommitted edits in it at that time.

- [ ] **Step 1:** Add `"go.mod"` to the app's file filter, `action.yml`'s `deps` description, and every README list of supported build files (grep for `libs.versions.toml`). README Go paragraph: github.com paths need no lookup; other domains are looked up the way `go get` does; `golang.org/x/*` is checked through its GitHub mirror; `// indirect` modules are skipped.
- [ ] **Step 2: Real run.** Write a go.mod with `github.com/spf13/cobra`, `golang.org/x/net`, `google.golang.org/grpc`, `go.uber.org/zap`, `gopkg.in/yaml.v3`, `k8s.io/client-go`, `cloud.google.com/go/storage`, one `// indirect` line and one local replace, and run `GITHUB_TOKEN=placeholder ./gradlew.bat -q check-repos --args="--deps FILE --no-ai"`. Expected: the mapping summary lists 7 modules mapped to 7 repos (cobra, golang/net, grpc-go, uber-go/zap, go-yaml/yaml, kubernetes/client-go, google-cloud-go) and the local replace as not checked; GitHub then answers 401 for the placeholder token.
- [ ] **Step 3:** `./gradlew.bat test` — Expected: all pass. Commit `git commit -m "Accept go.mod in the app, the action and the README"`.
