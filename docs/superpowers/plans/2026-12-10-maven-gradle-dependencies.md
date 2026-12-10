# Maven and Gradle Dependencies Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Load `pom.xml`, `build.gradle(.kts)` or `libs.versions.toml`, map each direct dependency to its GitHub repo through Maven Central, and check those repos, alongside the existing npm support.

**Architecture:** Shared types and the parallel lookup loop move from `NpmRegistry` into a new `Dependencies` class. `JavaBuildFiles` reads the three Java formats as text (no build code runs). `MavenCentral` maps `group:artifact` to a repo via `maven-metadata.xml` → release POM → scm/url → parent chain. `Dependencies.read/lookUp` pick the format by file name for `Main` and `App`.

**Tech Stack:** Java 21, `java.net.http`, JDK `DocumentBuilderFactory`, the project's `Json`, JavaFX 21, JUnit 5, `com.sun.net.httpserver.HttpServer` fakes.

**Spec:** `docs/superpowers/specs/2026-12-10-maven-gradle-dependencies-design.md`

## Global Constraints
- No code from the checked project ever runs. Gradle files are read as text.
- XML parsing disables DTDs, external entities and XInclude (`disallow-doctype-decl` = true, `FEATURE_SECURE_PROCESSING`, `setXIncludeAware(false)`, `setExpandEntityReferences(false)`).
- Maven base: `https://repo1.maven.org/maven2`. No auth headers. Up to 5 parent levels.
- Exact reasons:
  - `not found on Maven Central`
  - `no repository listed`
  - `repository not on GitHub: <host>`
  - `Maven Central error: <status or message>`
  - `name set by a variable`
  - `not a Maven dependency this tool can read`
- The npm reasons and behavior are unchanged. `--npm` keeps working.
- A Maven dependency's `name` is `group:artifact`. `dev` means test-only.
- Build and test: `.\gradlew.bat test` with `JAVA_HOME` set to JDK 21. The existing 72 tests stay green (only type names change).
- Work on a branch, never `main`. Never stage the user's uncommitted `App.java` import reordering or `RepoHealth.java`. For `App.java`, apply each task's edit to `git show HEAD:` content and stage that blob, as done before.

## Review Focus
1. A `pom.xml` with an XXE payload (`<!DOCTYPE … SYSTEM "file:///…">`): it is rejected or ignored and never resolved. *(Task 2 test)*
2. Braces and `//` inside strings or comments in a Gradle file (`"a{b"`, `// }`): block detection isn't thrown off. *(Task 3 test)*
3. A catalog alias with dashes or underscores (`junit-jupiter`, `jackson_core`) matches `libs.junit.jupiter` / `libs.jackson.core`. *(Task 3 test)*
4. A POM whose `<scm>` points to GitLab while its parent points to GitHub: the parent chain is still followed (finding the GitHub repo); only with no GitHub link anywhere does the reason name the first host found. *(Task 4 test)*
5. `maven-metadata.xml` that has `<latest>` but no `<release>` (snapshots only): `<latest>` is used. *(Task 4 test)*

---

### Task 1: Move shared types into `Dependencies` (no behavior change)

**Files:**
- Create: `src/repomonitor/Dependencies.java`
- Modify: `src/repomonitor/NpmRegistry.java`, `src/repomonitor/Main.java`, `src/repomonitor/App.java`
- Modify tests: `test/repomonitor/NpmRegistryTest.java`, `test/repomonitor/MainTest.java`
- Create test: `test/repomonitor/DependenciesTest.java`

**Interfaces:**
- Produces, in `final class Dependencies`:
  - `record Dependency(String name, String spec, boolean dev)`
  - `record Unmapped(Dependency dependency, String reason)`
  - `record Mapping(Map<String, List<Dependency>> repos, List<Unmapped> unmapped)`, with `packageCount()` and `label(repo)` as today.
  - `record Resolution(String repo, String reason)`, with `static Resolution repo(String)` and `static Resolution none(String reason)`.
  - `record Parsed(String ecosystem, List<Dependency> deps, List<Unmapped> unread)`. `ecosystem` is `"npm"` or `"maven"`.
  - `static Mapping map(List<Dependency> deps, List<Unmapped> unread, Function<Dependency, Resolution> resolve) throws InterruptedException`. It runs 8 at a time. `unread` comes first in `unmapped`, followed by failed lookups in file order. Resolvers handle their own network errors; an unexpected exception inside `resolve` becomes `none("lookup error: " + message)`.
  - `static Parsed read(Path file) throws IOException`. It dispatches on the file name; in this task only `package.json` is supported. Anything else throws `IllegalArgumentException("Not a supported build file (use package.json, pom.xml, build.gradle(.kts) or libs.versions.toml)")`. It keeps the UTF-8 message from `NpmRegistry.read`.
  - `static Mapping lookUp(Parsed p) throws InterruptedException`: npm uses `new NpmRegistry()::resolve`.
- `NpmRegistry` keeps `parse`, `repoFromUrl` and `hostOf`. It gains `Resolution resolve(Dependency)`, which is the old private resolve/lookUp. `map(List<Dependency>)` stays and delegates to `Dependencies.map(deps, List.of(), this::resolve)`. Remove `NpmRegistry.read`.

- [ ] **Step 1: Write the failing tests**
  - `DependenciesTest.unsupportedFileName` (with `@TempDir`): `read(dir/"setup.py")` throws with the message above.
  - `DependenciesTest.unreadComeFirst`: `map([a], [Unmapped(x,"r")], d -> Resolution.none("q"))` gives `unmapped` = `[x/r, a/q]`.
  - Move the UTF-8 test from NpmRegistryTest to `DependenciesTest.readExplainsFilesThatAreNotUtf8`, calling `Dependencies.read`, which returns `Parsed("npm", [a], [])`.
  - In the existing tests, change the type names from `NpmRegistry.X` to `Dependencies.X`.
- [ ] **Step 2: Run them and confirm they fail.** Run `.\gradlew.bat test`. Expected: a compile failure, because `Dependencies` doesn't exist.
- [ ] **Step 3: Implement it.** Move the code without changing behavior. In `Main`, `loadNpm` calls `Dependencies.read` and `Dependencies.lookUp`. In `App`, `loadNpmPackages` does the same. The `npm` fields keep their names until Task 5.
- [ ] **Step 4: Run all the tests.** Expected: 72 or more, all passing.
- [ ] **Step 5: Commit:** `Move shared dependency types into Dependencies`.

### Task 2: Read `pom.xml`

**Files:**
- Create: `src/repomonitor/JavaBuildFiles.java`
- Test: `test/repomonitor/JavaBuildFilesTest.java`

**Interfaces:**
- Produces: `static Dependencies.Parsed pom(String xml)`. It returns ecosystem `"maven"`. Invalid XML throws `IllegalArgumentException("Not a valid pom.xml: …")`.

- [ ] **Step 1: Write the failing tests**
  - `pomReadsDependenciesWithScopes`:
    - `<dependencies>` holding `org.a:x` (no scope), `org.b:y` (`<scope>test</scope>`) and `org.c:z` (`<scope>runtime</scope>`) gives `[org.a:x(false), org.b:y(true), org.c:z(false)]`.
    - `spec` is the `<version>` text, or `""`.
  - `pomIgnoresManagementAndPlugins`: entries under `<dependencyManagement>` and under `<build><plugins>` are not returned.
  - `pomNameFromVariable`: `<groupId>${project.groupId}</groupId>` is unread, with reason `name set by a variable` and name `${project.groupId}:x`.
  - `pomRejectsExternalEntities`:
    - an `<!DOCTYPE project [<!ENTITY e SYSTEM "file:///C:/Windows/win.ini">]>` with `<groupId>&e;</groupId>` throws `IllegalArgumentException`;
    - the message starts with `Not a valid pom.xml`;
    - no dependency is returned.
  - `pomWithNoDependencies`: `<project/>` gives empty deps and empty unread.
- [ ] **Step 2: Run them and confirm they fail.** Expected: a compile failure.
- [ ] **Step 3: Implement `pom`.** Use `DocumentBuilderFactory` with the Global Constraints features. Read only `project/dependencies/dependency`, as direct children, using `getChildNodes` and not `getElementsByTagName` on the whole document.
- [ ] **Step 4: Run the tests.** Expected: PASS.
- [ ] **Step 5: Commit:** `Read dependencies from pom.xml`.

### Task 3: Read Gradle files and version catalogs

**Files:**
- Modify: `src/repomonitor/JavaBuildFiles.java`
- Test: `test/repomonitor/JavaBuildFilesTest.java`, and a fixture copied from this project: `test/repomonitor/fixtures/build.gradle.kts`

**Interfaces:**
- Produces:
  - `static Map<String, String> catalog(String toml)`: accessor → `g:a`. The accessor is the alias lower-cased, with `-` and `_` turned into `.`. Only the `[libraries]` section is read.
  - `static Dependencies.Parsed catalogFile(String toml)`: every library, `dev=false`, ecosystem `"maven"`.
  - `static Dependencies.Parsed gradle(String text, Map<String, String> catalog)`.

- [ ] **Step 1: Write the failing tests**
  - `gradleKotlinAndGroovyForms`. The input has:
    - `implementation("org.a:x:1")`
    - `api 'org.b:y:2'`
    - `testImplementation("org.c:z")`
    - `implementation(platform("org.d:bom:3"))`
    - `runtimeOnly group: 'org.e', name: 'w', version: '4'`
    - `implementation("org.f:v:5:linux@jar")`
    
    It gives `org.a:x`, `org.b:y`, `org.c:z(dev)`, `org.d:bom`, `org.e:w` and `org.f:v`, in that order.
  - `gradleCatalogReferences`: with the catalog `{"junit.jupiter" → "org.junit.jupiter:junit-jupiter"}`:
    - `testImplementation(libs.junit.jupiter)` gives that dependency as dev;
    - `implementation(libs.missing)` is unread with reason `not a Maven dependency this tool can read`.
  - `gradleVariablesAndUnknownLines`:
    - `implementation("org.a:$name:1")` gives `name set by a variable`;
    - `implementation(project(":core"))`, `implementation(kotlin("stdlib"))` and `implementation(files("x.jar"))` are unread, each named with its trimmed line.
  - `gradleOnlyInsideDependenciesBlocks`:
    - a coordinate string in `repositories { }` or `plugins { }` is ignored;
    - two `dependencies { }` blocks are both read;
    - `// implementation("org.no:no:1")` is ignored, and so is `/* … */`.
  - `gradleBracesInStringsAndComments`: `implementation("org.a:x:1") // }` followed by `implementation("org.b:y:2")` in the same block gives both.
  - `catalogForms`:
    - `a = "org.a:x:1"`
    - `jackson_core = { module = "com.f:jackson-core", version.ref = "j" }`
    - `junit-jupiter = { group = "org.junit.jupiter", name = "junit-jupiter" }`
    - a `[versions]` entry is ignored.
    
    Accessors: `a`, `jackson.core`, `junit.jupiter`.
  - `readsThisProjectsBuildFile`: the fixture gives `com.anthropic:anthropic-java`, `org.junit:junit-bom`, `org.junit.jupiter:junit-jupiter(dev)` and `org.junit.platform:junit-platform-launcher(dev)`, with nothing unread.
- [ ] **Step 2: Run them and confirm they fail.**
- [ ] **Step 3: Implement it.**
  - First blank out comments, outside strings.
  - Find each `dependencies` followed by `{` and match braces, ignoring braces inside strings.
  - Within each block, treat each non-blank statement line as one dependency: a coordinate string, the map form, a `libs.` reference, or unread.
  - Strip the version, classifier and `@ext` from coordinates.
  - Dev means the configuration name starts with `test`.
- [ ] **Step 4: Run the tests.** Expected: PASS.
- [ ] **Step 5: Commit:** `Read dependencies from Gradle files and version catalogs`.

### Task 4: Find repos on Maven Central

**Files:**
- Create: `src/repomonitor/MavenCentral.java`
- Test: `test/repomonitor/MavenCentralTest.java`

**Interfaces:**
- Consumes: `Dependencies.Resolution`, `Dependencies.map`, `NpmRegistry.repoFromUrl`, `NpmRegistry.hostOf`.
- Produces: `MavenCentral()`, `MavenCentral(String base)`, `Dependencies.Resolution resolve(Dependencies.Dependency d)` and `Dependencies.Mapping map(List<Dependency>)`.

- [ ] **Step 1: Write the failing tests** against a fake server that serves metadata and POM paths:
  - `scmUrlFirst`: the `com.anthropic:anthropic-java` metadata has `<release>3.17.0</release>`, and its POM has `<scm><url>https://github.com/anthropics/anthropic-sdk-java</url>`. Expected repo: `anthropics/anthropic-sdk-java`.
  - `fallbackOrder`:
    - with only `<scm><connection>scm:git:git://github.com/o/c.git`, the repo is `o/c`;
    - with only a project `<url>https://github.com/o/u</url>`, the repo is `o/u`.
  - `followsParents`: `com.google.guava:guava`'s POM has no GitHub link and names `<parent>` `com.google.guava:guava-parent:33.0.0-jre`, whose POM has `<scm><url>https://github.com/google/guava`. Expected: `google/guava`.
  - `parentAfterNonGitHubScm`: the POM's scm is `https://gitlab.com/o/r`, and its parent's is GitHub `o/p`. Expected: `o/p`. With no GitHub link anywhere, the reason is `repository not on GitHub: gitlab.com`.
  - `latestWhenNoRelease`: metadata with only `<latest>1.0-SNAPSHOT</latest>` fetches that POM.
  - `reasons`:
    - metadata 404 gives `not found on Maven Central`;
    - a POM with no scm or url and no parent gives `no repository listed`;
    - metadata 500 gives `Maven Central error: 500`;
    - an unreachable base gives a reason starting with `Maven Central error:`.
  - `stopsAfterFiveParents`: a parent chain of 7 with no repo gives `no repository listed`, after at most 6 POM requests.
- [ ] **Step 2: Run them and confirm they fail.**
- [ ] **Step 3: Implement it.**
  - Build paths as `base + "/" + group.replace('.', '/') + "/" + artifact + "/"`.
  - Parse the XML with the same hardened factory, so move the factory into `JavaBuildFiles` as a package-private `static DocumentBuilder secureXml()`.
  - Strip a leading `scm:git:` or `scm:` before calling `repoFromUrl`.
  - Remember the first non-GitHub host for the reason.
  - Use a 10-second connect timeout and a 20-second request timeout.
- [ ] **Step 4: Run all the tests.** Expected: PASS.
- [ ] **Step 5: Commit:** `Map Maven dependencies to GitHub repos via Maven Central`.

### Task 5: Wire up all four file types, front ends and README

**Files:**
- Modify: `src/repomonitor/Dependencies.java`, `src/repomonitor/Main.java`, `src/repomonitor/App.java`, `README.md`
- Test: `test/repomonitor/DependenciesTest.java`, `test/repomonitor/MainTest.java`

**Interfaces:**
- Consumes: everything above.
- `Dependencies.read` dispatches:
  - `package.json` → npm;
  - `pom.xml` → `JavaBuildFiles.pom`;
  - `build.gradle` / `build.gradle.kts` → `JavaBuildFiles.gradle(text, catalog)`, where the catalog comes from the first `gradle/libs.versions.toml` found in the file's folder or up to 3 parents (an empty map if none);
  - `libs.versions.toml` → `catalogFile`.
  
  File names are compared case-insensitively. `lookUp` uses `MavenCentral` for `"maven"`.
- `Main.npmSummary(Mapping)` becomes `Main.depsSummary(String ecosystem, Mapping)`. The line starts with `<ecosystem>: ` and uses "dependencies" or "dependency" for maven and "packages" or "package" for npm. The npm text stays exactly as before.

- [ ] **Step 1: Write the failing tests**
  - `DependenciesTest.dispatchesByFileName` (`@TempDir`): write each of the four files with one dependency and check the ecosystem and name.
  - For `build.gradle.kts` in `dir/app/` that uses `libs.foo`, with `dir/gradle/libs.versions.toml` defining `foo`, the result is the catalog's `g:a`.
  - `MainTest`: the existing npm summary tests call `depsSummary("npm", m)` and keep their output. A new test: `depsSummary("maven", m)` with 3 mapped and 1 unread gives `maven: 4 dependencies, 3 mapped to 2 repos, 1 not mapped:` followed by the line.
- [ ] **Step 2: Run them and confirm they fail.**
- [ ] **Step 3: Implement it.**
  - **Main:**
    - add `--deps FILE`; `--npm` is an alias for it, and giving both, or either twice, gives `Give only one dependency file.`;
    - the USAGE line becomes `  --deps FILE         also check the GitHub repos behind a build file's dependencies (package.json, pom.xml, build.gradle(.kts), libs.versions.toml)`, plus `  --npm FILE          same as --deps`;
    - the "None of the … could be mapped" message keeps npm's wording for npm and says `dependencies` for maven.
  - **App:**
    - the link becomes `Load dependencies…`, with the tooltip `Check the GitHub repos behind a project's dependencies: package.json, pom.xml, build.gradle(.kts) or libs.versions.toml.`;
    - the file filter is `Build files` for `package.json`, `pom.xml`, `build.gradle`, `build.gradle.kts` and `libs.versions.toml`, plus "All files";
    - the column title becomes `Dependency`;
    - the detail prefix becomes `<ecosystem>: <label>.`, so store the `Parsed.ecosystem` next to the mapping;
    - the dialog and status text say "dependencies" for maven;
    - the CSV header `package` becomes `dependency`.
  - **README:** rename the section to `## Check a project's dependencies`, add a Maven/Gradle part (what's read, Maven Central lookup, parents, not running Gradle, reasons), and mention `--deps`.
- [ ] **Step 4: Run all the tests, then check by hand.** Run `.\gradlew.bat check-repos --args="--deps build.gradle.kts --no-ai --no-fork-search"` with a placeholder `GITHUB_TOKEN`. Expected: a `maven: 4 dependencies, …` summary from real Maven Central, with `anthropics/anthropic-sdk-java` and `junit-team/junit5` (or wherever its POM points) among the repos.
- [ ] **Step 5: Commit:** `Check Maven and Gradle dependencies from the app and command line`.
