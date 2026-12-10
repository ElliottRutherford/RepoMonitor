# Check a Java project's Maven and Gradle dependencies

## Why
The npm feature turned "check these repos" into "check what my project depends on". Java teams need the same,
and supporting Gradle lets Repo Health Monitor check its own dependencies: a strong portfolio demo. Same goal
as before: a portfolio piece that grows into a tool teams run on their codebases.

## Goals
- Read `pom.xml`, `build.gradle`, `build.gradle.kts` and `gradle/libs.versions.toml`, find the GitHub repo
  behind each direct dependency through Maven Central, and check those repos with the existing checker.
- Report every dependency that could not be read or mapped, with the reason. Nothing disappears silently.
- One entry point for all build files, in the app and on the command line, picked by file name.

## Non-goals (for now)
- Running Gradle or Maven, transitive dependencies, multi-module builds (one file at a time; the user can
  load each module's file).
- Gradle plugins (`plugins { }`), Kotlin shorthands (`kotlin("stdlib")`), project dependencies
  (`project(":core")`), `files(...)`.
- Repositories other than Maven Central (Google's Maven for `androidx`, private Nexus/Artifactory).
- Versions, vulnerabilities, licenses.

## Anti-goals
- Executing any code from the project being checked (why Gradle is read as text, approach A).
- Resolving XML external entities in `pom.xml` (XXE): the parser must disable DTDs and external entities.
- Silently dropping a dependency line it could not understand.
- Any change for people who don't load a build file; `--npm` keeps working.

## Approaches considered (how to read Gradle builds)
- **A. Read the text. Chosen.** Pick out literal coordinates and version-catalog entries, parse `pom.xml`
  as XML. Fast, safe, no JDK needed; misses coordinates built from variables and says so.
- B. Run `gradlew dependencies`. Exact, but runs untrusted build code, slow, needs the right JDK. Rejected.
- C. Maven only for now. Least work, but the tool could not check itself. Rejected.

## Design

### Shared code (refactor, no behavior change)
- Move `Dependency`, `Unmapped` and `Mapping` out of `NpmRegistry` into a new `Dependencies` class, together
  with the 8-at-a-time lookup loop, as `static Mapping map(List<Dependency>, Function<Dependency, Resolution>)`.
  `NpmRegistry.map` becomes a call to it. Existing npm tests pass unchanged apart from the type names.
- `Dependencies.read(Path)` dispatches by file name: `package.json` → npm; `pom.xml` → Maven;
  `build.gradle` / `build.gradle.kts` → Gradle; `libs.versions.toml` → catalog. Other names: "Not a
  supported build file (use package.json, pom.xml, build.gradle(.kts) or libs.versions.toml)".
  The UTF-8 check from `NpmRegistry.read` moves here.

### Reading Java build files (new class `JavaBuildFiles`)
A Maven dependency is named `group:artifact`. `dev` means test-only (Maven `<scope>test</scope>`, Gradle
configurations starting with `test`).
- **pom.xml:** `<project><dependencies><dependency>` only (not `<dependencyManagement>`, not plugins).
  `${...}` in groupId or artifactId: unread, reason "name set by a variable". Versions are ignored (see lookup).
  Parser: JDK `DocumentBuilderFactory` with DTDs, external entities and XInclude disabled.
- **build.gradle(.kts):** only inside `dependencies { ... }` blocks (found by brace matching, comments and
  strings skipped). Recognised forms, Groovy and Kotlin:
  - `<config>("g:a:v")`, `<config> 'g:a:v'`, with `platform(...)` / `enforcedPlatform(...)` wrappers and an
    optional version, classifier or `@ext`;
  - Groovy map form `<config> group: 'g', name: 'a', version: 'v'`;
  - catalog references `<config>(libs.foo.bar)` / `libs.foo.bar`, resolved through `gradle/libs.versions.toml`
    found next to the build file or in a parent folder (up to 3 levels);
  - a coordinate containing `$` → unread, reason "name set by a variable";
  - any other non-blank line in the block (e.g. `project(":x")`, `kotlin("stdlib")`, `files(...)`) → unread,
    reason "not a Maven dependency this tool can read", with the line as the name.
- **libs.versions.toml** (loaded on its own): every `[libraries]` entry, in the forms `x = "g:a:v"`,
  `x = { module = "g:a", ... }` and `x = { group = "g", name = "a", ... }`. A line-based reader is enough; no
  TOML library.

### Finding the repo (new class `MavenCentral`)
- Base `https://repo1.maven.org/maven2`, package-private constructor taking a base for tests. No auth headers.
- For `g:a`: fetch `<base>/<g with dots as slashes>/<a>/maven-metadata.xml`, take `<release>` (else
  `<latest>`), fetch that version's `.pom`. Declared versions are ignored: the newest release says where the
  project lives now, and it avoids resolving `${...}` versions and BOMs.
- Repo URL: from the POM's `<scm><url>`, then `<scm><connection>`, then `<scm><developerConnection>`,
  then the project `<url>`, using the first one `NpmRegistry.repoFromUrl` maps to GitHub (after stripping a
  leading `scm:git:` or `scm:`). If none is on GitHub, follow `<parent>` (its own g/a/version) up to 5 levels.
- Reasons: "not found on Maven Central", "no repository listed", "repository not on GitHub: <host>"
  (host of the first scm/url found), "Maven Central error: <status or message>".

### Front ends
- **Command line:** `--deps FILE` takes any supported file; `--npm FILE` stays as an alias. The summary
  line starts with the ecosystem: `maven: 12 dependencies, 9 mapped to 8 repos, 3 not mapped:`.
- **Desktop app:** "Load package.json…" becomes "Load dependencies…", with a file filter for all four names;
  everything else (Package column, dialog, guards) works as for npm. The column title becomes "Dependency".
- README: the npm section becomes "Check a project's dependencies", covering npm, Maven and Gradle.

### Tests
- `JavaBuildFilesTest`: pom (scopes, dependencyManagement ignored, `${}` names, an XXE payload is not
  resolved); Gradle Kotlin and Groovy forms, platform wrappers, map form, catalog references, `$` names,
  unreadable lines listed, comments and braces in strings; catalog forms.
- `MavenCentralTest` against a fake server: metadata → release → POM scm, fallback order, parent chain,
  404, non-GitHub scm, server error.
- This project's own `build.gradle.kts` as a fixture: maps `com.anthropic:anthropic-java` to
  `anthropics/anthropic-sdk-java` (fake server) and lists the junit entries.

## Left to the builder
- Exact regexes and brace matcher, provided the tests above pass.
- Whether `JavaBuildFiles` is one class or split per format.
