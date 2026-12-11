package repomonitor;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static repomonitor.LockFilesTest.dep;
import static repomonitor.LockFilesTest.locked;

/** yarn.lock, pnpm-lock.yaml and uv.lock. */
class MoreLockFilesTest {

    static final String PNPM9 = """
            lockfileVersion: '9.0'

            settings:
              autoInstallPeers: true

            importers:

              .:
                dependencies:
                  express:
                    specifier: ^4.18.0
                    version: 4.18.2
                  react-dom:
                    specifier: ^18.2.0
                    version: 18.2.0(react@18.2.0)
                devDependencies:
                  '@types/node':
                    specifier: ^20.0.0
                    version: 20.1.0

              packages/web:
                dependencies:
                  lodash:
                    specifier: ^4.17.0
                    version: 4.17.21
                  mine:
                    specifier: workspace:*
                    version: link:../mine

            packages:

              '@types/node@20.1.0':
                resolution: {integrity: sha512-x}

              express@4.18.2:
                resolution: {integrity: sha512-x}
                engines: {node: '>= 0.10.0'}

            snapshots:

              '@types/node@20.1.0':
                dependencies:
                  undici-types: 5.26.5

              express@4.18.2:
                dependencies:
                  qs: 6.11.0
                transitivePeerDependencies:
                  - supports-color

              lodash@4.17.21: {}

              qs@6.11.0:
                dependencies:
                  side-channel: 1.0.4

              react-dom@18.2.0(react@18.2.0):
                dependencies:
                  react: 18.2.0
                  scheduler: 0.23.0

              react@18.2.0: {}

              scheduler@0.23.0: {}

              side-channel@1.0.4: {}

              undici-types@5.26.5: {}
            """;

    @Test
    void pnpmV9DirectAndSnapshots() {
        LockFiles.Lock lock = LockFiles.pnpm(PNPM9, ".", List.of(dep("express", "^4.18.0", false), dep("@types/node", "^20.0.0", true)));
        assertEquals("pnpm-lock.yaml", lock.file());
        assertEquals(Map.of("express", "4.18.2", "@types/node", "20.1.0"), lock.direct());
        assertEquals(List.of(locked("qs", "6.11.0", List.of("express"), false), locked("side-channel", "1.0.4", List.of("express"), false),
                locked("undici-types", "5.26.5", List.of("@types/node"), true)), lock.transitive());
        assertNull(lock.note());
    }

    @Test
    void pnpmPeerSuffixDropped() {
        LockFiles.Lock lock = LockFiles.pnpm(PNPM9, ".", List.of(dep("react-dom", "^18.2.0", false)));
        assertEquals(Map.of("react-dom", "18.2.0"), lock.direct());
        assertEquals(List.of(locked("react", "18.2.0", List.of("react-dom"), false),
                locked("scheduler", "0.23.0", List.of("react-dom"), false)), lock.transitive());
    }

    @Test
    void pnpmWorkspaceImporterOnly() {
        LockFiles.Lock lock = LockFiles.pnpm(PNPM9, "packages/web", List.of(dep("lodash", "^4.17.0", false), dep("express", "^4", false)));
        assertEquals(Map.of("lodash", "4.17.21"), lock.direct());
        assertEquals(List.of(), lock.transitive());
    }

    @Test
    void pnpmLinkWalkedNotChecked() {
        LockFiles.Lock lock = LockFiles.pnpm(PNPM9, "packages/web", List.of(dep("mine", "workspace:*", false)));
        assertEquals(Map.of(), lock.direct());
    }

    @Test
    void pnpmV6Packages() {
        String v6 = """
                lockfileVersion: '6.0'

                dependencies:
                  express:
                    specifier: ^4.18.0
                    version: 4.18.2

                packages:

                  /express@4.18.2:
                    resolution: {integrity: sha512-x}
                    dependencies:
                      qs: 6.11.0
                    dev: false

                  /qs@6.11.0:
                    resolution: {integrity: sha512-x}
                    dev: false
                """;
        LockFiles.Lock lock = LockFiles.pnpm(v6, ".", List.of(dep("express", "^4.18.0", false)));
        assertEquals(Map.of("express", "4.18.2"), lock.direct());
        assertEquals(List.of(locked("qs", "6.11.0", List.of("express"), false)), lock.transitive());
    }

    @Test
    void pnpmAliasValueUsesRealPackage() {
        String v9 = """
                lockfileVersion: '9.0'
                importers:
                  .:
                    dependencies:
                      cliui:
                        specifier: ^8
                        version: 8.0.1
                snapshots:
                  cliui@8.0.1:
                    dependencies:
                      string-width-cjs: string-width@4.2.3
                  string-width@4.2.3: {}
                """;
        LockFiles.Lock lock = LockFiles.pnpm(v9, ".", List.of(dep("cliui", "^8", false)));
        assertEquals(List.of(locked("string-width", "4.2.3", List.of("cliui"), false)), lock.transitive());
    }

    @Test
    void pnpmGarbledNote() {
        LockFiles.Lock lock = LockFiles.read("pnpm-lock.yaml", "package.json", t -> LockFiles.pnpm(t, ".", List.of()), "{\"not\": \"yaml\"}");
        assertTrue(lock.note().startsWith("pnpm-lock.yaml couldn't be read ("), lock.note());
        LockFiles.Lock other = LockFiles.pnpm(PNPM9, "apps/none", List.of());
        assertEquals("pnpm-lock.yaml couldn't be read (it has no entry for apps/none); versions from package.json", other.note());
    }

    static final String YARN1 = """
            # THIS IS AN AUTOGENERATED FILE. DO NOT EDIT THIS FILE DIRECTLY.
            # yarn lockfile v1


            "@babel/core@^7.0.0", "@babel/core@^7.1.0":
              version "7.1.2"
              resolved "https://registry.yarnpkg.com/@babel/core/-/core-7.1.2.tgz#abc"
              integrity sha512-x
              dependencies:
                "@babel/types" "^7.1.0"
                debug "^4.1.0"

            "@babel/types@^7.1.0":
              version "7.1.3"
              resolved "https://registry.yarnpkg.com/@babel/types/-/types-7.1.3.tgz#abc"

            debug@^4.1.0, debug@^4.3.1:
              version "4.3.4"
              resolved "https://registry.yarnpkg.com/debug/-/debug-4.3.4.tgz#abc"
              dependencies:
                ms "2.1.2"

            express@^4.18.0:
              version "4.18.2"
              resolved "https://registry.yarnpkg.com/express/-/express-4.18.2.tgz#abc"
              dependencies:
                debug "^4.3.1"
                mine "file:../mine"
              optionalDependencies:
                fsevents "~2.3.2"

            fsevents@~2.3.2:
              version "2.3.3"
              resolved "https://registry.yarnpkg.com/fsevents/-/fsevents-2.3.3.tgz#abc"

            "mine@file:../mine":
              version "0.1.0"
              dependencies:
                left-pad "1.3.0"

            left-pad@1.3.0:
              version "1.3.0"
              resolved "https://registry.yarnpkg.com/left-pad/-/left-pad-1.3.0.tgz#abc"

            ms@2.1.2:
              version "2.1.2"
              resolved "https://registry.yarnpkg.com/ms/-/ms-2.1.2.tgz#abc"

            "sw@npm:string-width@^4.2.0":
              version "4.2.3"
              resolved "https://registry.yarnpkg.com/string-width/-/string-width-4.2.3.tgz#abc"
            """;

    @Test
    void yarnV1Graph() {
        LockFiles.Lock lock = LockFiles.yarn(YARN1, List.of(dep("express", "^4.18.0", false)));
        assertEquals("yarn.lock", lock.file());
        assertEquals(Map.of("express", "4.18.2"), lock.direct());
        assertEquals(List.of(locked("debug", "4.3.4", List.of("express"), false), locked("fsevents", "2.3.3", List.of("express"), false),
                locked("ms", "2.1.2", List.of("express"), false), locked("left-pad", "1.3.0", List.of("express"), false)), lock.transitive());
    }

    @Test
    void yarnV1MultiRangeKeyAndScoped() {
        LockFiles.Lock lock = LockFiles.yarn(YARN1, List.of(dep("@babel/core", "^7.1.0", true)));
        assertEquals(Map.of("@babel/core", "7.1.2"), lock.direct());
        assertEquals(List.of(locked("@babel/types", "7.1.3", List.of("@babel/core"), true), locked("debug", "4.3.4", List.of("@babel/core"), true),
                locked("ms", "2.1.2", List.of("@babel/core"), true)), lock.transitive());
    }

    @Test
    void yarnV1AliasAndFileDirect() {
        LockFiles.Lock lock = LockFiles.yarn(YARN1, List.of(dep("sw", "npm:string-width@^4.2.0", false), dep("mine", "file:../mine", false)));
        assertEquals(Map.of(), lock.direct());   // an alias names another package; a file: package isn't on the registry
        assertEquals(List.of(locked("left-pad", "1.3.0", List.of("mine"), false)), lock.transitive());
    }

    static final String BERRY = """
            # This file is generated by running "yarn install" inside your project.

            __metadata:
              version: 8
              cacheKey: 10c0

            "express@npm:^4.18.0":
              version: 4.18.2
              resolution: "express@npm:4.18.2"
              dependencies:
                debug: "npm:^4.3.1"
                mine: "workspace:packages/mine"
              checksum: 10c0/abc
              languageName: node
              linkType: hard

            "debug@npm:^4.3.1":
              version: 4.3.4
              resolution: "debug@npm:4.3.4"
              dependencies:
                ms: 2.1.2
              languageName: node
              linkType: hard

            "ms@npm:2.1.2":
              version: 2.1.2
              resolution: "ms@npm:2.1.2"
              languageName: node
              linkType: hard

            "mine@workspace:packages/mine":
              version: 0.0.0-use.local
              resolution: "mine@workspace:packages/mine"
              dependencies:
                left-pad: "npm:1.3.0"
              languageName: unknown
              linkType: soft

            "left-pad@npm:1.3.0":
              version: 1.3.0
              resolution: "left-pad@npm:1.3.0"
              languageName: node
              linkType: hard

            "sw@npm:string-width@^4.2.0":
              version: 4.2.3
              resolution: "string-width@npm:4.2.3"
              languageName: node
              linkType: hard
            """;

    @Test
    void yarnBerryNpmProtocol() {
        LockFiles.Lock lock = LockFiles.yarn(BERRY, List.of(dep("express", "^4.18.0", false)));
        assertEquals(Map.of("express", "4.18.2"), lock.direct());
        assertEquals(List.of(locked("debug", "4.3.4", List.of("express"), false), locked("ms", "2.1.2", List.of("express"), false),
                locked("left-pad", "1.3.0", List.of("express"), false)), lock.transitive());
    }

    @Test
    void yarnBerryWorkspaceWalkedAndAliasByRealName() {
        LockFiles.Lock lock = LockFiles.yarn(BERRY, List.of(dep("mine", "workspace:packages/mine", false), dep("sw", "npm:string-width@^4.2.0", false)));
        assertEquals(Map.of(), lock.direct());
        assertEquals(List.of(locked("left-pad", "1.3.0", List.of("mine"), false)), lock.transitive());
    }

    @Test
    void yarnGarbledNote() {
        LockFiles.Lock lock = LockFiles.read("yarn.lock", "package.json", t -> LockFiles.yarn(t, List.of()), "<<<<<<< HEAD\nexpress@^4:\n");
        assertTrue(lock.note().startsWith("yarn.lock couldn't be read ("), lock.note());
    }

    static final String UV = """
            version = 1
            requires-python = ">=3.12"

            [[package]]
            name = "anyio"
            version = "4.6.0"
            source = { registry = "https://pypi.org/simple" }
            dependencies = [
                { name = "idna" },
                { name = "sniffio" },
            ]
            sdist = { url = "https://files.pythonhosted.org/x.tar.gz", hash = "sha256:x", size = 1 }
            wheels = [
                { url = "https://files.pythonhosted.org/x.whl", hash = "sha256:x", size = 1 },
            ]

            [[package]]
            name = "idna"
            version = "3.10"
            source = { registry = "https://pypi.org/simple" }

            [[package]]
            name = "mine"
            version = "0.1.0"
            source = { git = "https://github.com/o/mine?rev=abc#abc" }
            dependencies = [
                { name = "six" },
            ]

            [[package]]
            name = "myproj"
            version = "0.1.0"
            source = { editable = "." }
            dependencies = [
                { name = "anyio" },
                { name = "mine" },
                { name = "numpy", version = "2.1.0", source = { registry = "https://pypi.org/simple" } },
            ]

            [package.optional-dependencies]
            plot = [
                { name = "pillow" },
            ]

            [package.dev-dependencies]
            dev = [
                { name = "pytest" },
            ]

            [package.metadata]
            requires-dist = [{ name = "anyio", specifier = ">=4" }]

            [[package]]
            name = "numpy"
            version = "1.26.4"
            source = { registry = "https://pypi.org/simple" }

            [[package]]
            name = "numpy"
            version = "2.1.0"
            source = { registry = "https://pypi.org/simple" }

            [[package]]
            name = "pillow"
            version = "10.0.0"
            source = { registry = "https://pypi.org/simple" }

            [[package]]
            name = "pytest"
            version = "8.3.3"
            source = { registry = "https://pypi.org/simple" }
            dependencies = [
                { name = "pluggy" },
            ]

            [[package]]
            name = "pluggy"
            version = "1.5.0"
            source = { registry = "https://pypi.org/simple" }

            [[package]]
            name = "six"
            version = "1.16.0"
            source = { registry = "https://pypi.org/simple" }

            [[package]]
            name = "sniffio"
            version = "1.3.1"
            source = { registry = "https://pypi.org/simple" }
            """;

    @Test
    void uvGraph() {
        LockFiles.Lock lock = LockFiles.uv(UV, List.of(dep("AnyIO", ">=4", false), dep("pytest", ">=8", true)));
        assertEquals("uv.lock", lock.file());
        assertEquals(Map.of("AnyIO", "4.6.0", "pytest", "8.3.3"), lock.direct());
        assertEquals(List.of(locked("idna", "3.10", List.of("AnyIO"), false), locked("sniffio", "1.3.1", List.of("AnyIO"), false),
                locked("pluggy", "1.5.0", List.of("pytest"), true)), lock.transitive());
    }

    @Test
    void uvTwoVersionsNamedByVersion() {
        LockFiles.Lock lock = LockFiles.uv(UV, List.of(dep("numpy", ">=1", false)));
        assertEquals(Map.of("numpy", "2.1.0"), lock.direct());   // the version the project's own entry names
    }

    @Test
    void uvRootFromEditableAndOptional() {
        LockFiles.Lock lock = LockFiles.uv(UV, List.of(dep("pillow", ">=10", false)));
        assertEquals(Map.of("pillow", "10.0.0"), lock.direct());
    }

    @Test
    void uvGitWalked() {
        LockFiles.Lock lock = LockFiles.uv(UV, List.of(dep("mine", "", false)));
        assertEquals(Map.of(), lock.direct());
        assertEquals(List.of(locked("six", "1.16.0", List.of("mine"), false)), lock.transitive());
    }

    @Test
    void readFindsPnpmInWorkspaceRoot(@TempDir Path dir) throws Exception {
        Path web = Files.createDirectories(dir.resolve("packages").resolve("web"));
        Files.writeString(web.resolve("package.json"), "{\"dependencies\": {\"lodash\": \"^4.17.0\"}}");
        Files.writeString(dir.resolve("pnpm-workspace.yaml"), "packages:\n  - 'packages/*'\n");
        Files.writeString(dir.resolve("pnpm-lock.yaml"), PNPM9);
        LockFiles.Lock lock = Dependencies.read(web.resolve("package.json")).lock();
        assertEquals("pnpm-lock.yaml", lock.file());
        assertEquals(Map.of("lodash", "4.17.21"), lock.direct());
    }

    @Test
    void readFindsYarnLock(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("package.json"), "{\"dependencies\": {\"express\": \"^4.18.0\"}}");
        Files.writeString(dir.resolve("yarn.lock"), YARN1);
        assertEquals(Map.of("express", "4.18.2"), Dependencies.read(dir.resolve("package.json")).lock().direct());
    }

    @Test
    void packageLockWinsOverYarn(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("package.json"), "{\"dependencies\": {\"express\": \"^4.18.0\"}}");
        Files.writeString(dir.resolve("yarn.lock"), YARN1);
        Files.writeString(dir.resolve("package-lock.json"), LockFilesTest.EXPRESS);
        assertEquals("package-lock.json", Dependencies.read(dir.resolve("package.json")).lock().file());
    }

    @Test
    void readFindsUvLockAbove(@TempDir Path dir) throws Exception {
        Path member = Files.createDirectories(dir.resolve("libs").resolve("core"));
        Files.writeString(member.resolve("pyproject.toml"), "[project]\nname = \"core\"\ndependencies = [\"anyio>=4\"]\n");
        Files.writeString(dir.resolve("pyproject.toml"), "[project]\nname = \"root\"\n\n[tool.uv.workspace]\nmembers = [\"libs/*\"]\n");
        Files.writeString(dir.resolve("uv.lock"), UV);
        LockFiles.Lock lock = Dependencies.read(member.resolve("pyproject.toml")).lock();
        assertEquals("uv.lock", lock.file());
        assertEquals(Map.of("anyio", "4.6.0"), lock.direct());
    }

    @Test
    void poetryProjectIgnoresUvLock(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("pyproject.toml"), "[tool.poetry]\nname = \"x\"\n\n[tool.poetry.dependencies]\nanyio = \"^4\"\n");
        Files.writeString(dir.resolve("uv.lock"), UV);
        assertNull(Dependencies.read(dir.resolve("pyproject.toml")).lock());
    }

    @Test
    void pnpmLinkAndFileAreWalked() {
        String v9 = """
                lockfileVersion: '9.0'
                importers:
                  packages/web:
                    dependencies:
                      mine:
                        specifier: workspace:*
                        version: link:../mine
                      local:
                        specifier: file:packages/local
                        version: file:packages/local
                  packages/mine:
                    dependencies:
                      qs:
                        specifier: 6.5.2
                        version: 6.5.2
                snapshots:
                  local@file:packages/local:
                    dependencies:
                      left-pad: 1.3.0
                  left-pad@1.3.0: {}
                  qs@6.5.2: {}
                """;
        LockFiles.Lock lock = LockFiles.pnpm(v9, "packages/web", List.of(dep("mine", "workspace:*", false), dep("local", "file:packages/local", false)));
        assertEquals(Map.of(), lock.direct());
        assertEquals(List.of(locked("qs", "6.5.2", List.of("mine"), false), locked("left-pad", "1.3.0", List.of("local"), false)),
                lock.transitive());
    }

    @Test
    void pnpmBlockScalarDoesNotBreakTheLock() {
        String v9 = """
                lockfileVersion: '9.0'
                importers:
                  .:
                    dependencies:
                      request:
                        specifier: 2.88.0
                        version: 2.88.0
                packages:
                  request@2.88.0:
                    resolution: {integrity: sha512-x}
                    deprecated: |-
                      request has been deprecated:
                      see https://github.com/request/request/issues/3142
                snapshots:
                  request@2.88.0:
                    dependencies:
                      qs: 6.5.3
                  qs@6.5.3: {}
                """;
        LockFiles.Lock lock = LockFiles.read("pnpm-lock.yaml", "package.json", t -> LockFiles.pnpm(t, ".", List.of(dep("request", "2.88.0", false))), v9);
        assertNull(lock.note());
        assertEquals(List.of(locked("qs", "6.5.3", List.of("request"), false)), lock.transitive());
    }

    @Test
    void uvDevGroupsOnlyFromTheProject() {
        String text = UV.replace("""
                [[package]]
                name = "idna"
                version = "3.10"
                source = { registry = "https://pypi.org/simple" }
                """, """
                [[package]]
                name = "idna"
                version = "3.10"
                source = { registry = "https://pypi.org/simple" }

                [package.dev-dependencies]
                test = [
                    { name = "pytest" },
                ]
                """);
        LockFiles.Lock lock = LockFiles.uv(text, List.of(dep("anyio", ">=4", false)));
        assertEquals(List.of("idna", "sniffio"), lock.transitive().stream().map(LockFiles.Locked::name).toList());
    }

    @Test
    void yarnV1GitSourcesAreNotChecked() {
        String text = """
                # yarn lockfile v1


                foo@^1.0.0:
                  version "1.0.0"
                  resolved "git+https://github.com/o/foo.git#abc"

                bar@o/bar#1a2b3c:
                  version "9.9.9"
                  resolved "https://codeload.github.com/o/bar/tar.gz/1a2b3c"
                """;
        LockFiles.Lock lock = LockFiles.yarn(text, List.of(dep("foo", "^1.0.0", false), dep("bar", "o/bar#1a2b3c", false)));
        assertEquals(Map.of(), lock.direct());
    }

    static final String UV_CORE = """

            [[package]]
            name = "core"
            version = "0.1.0"
            source = { editable = "libs/core" }
            dependencies = [
                { name = "numpy", version = "1.26.4", source = { registry = "https://pypi.org/simple" } },
            ]
            """;

    @Test
    void uvMemberDependency() {
        String text = UV.replace("    { name = \"numpy\", version = \"2.1.0\", source = { registry = \"https://pypi.org/simple\" } },\n", "") + UV_CORE;
        assertEquals(Map.of("numpy", "1.26.4"), LockFiles.uv(text, List.of(dep("numpy", ">=1", false))).direct());
    }

    @Test
    void uvTwoLocalsDisagree() {
        assertEquals(Map.of(), LockFiles.uv(UV + UV_CORE, List.of(dep("numpy", ">=1", false))).direct());
    }

    @Test
    void yarnResolutionsFallback() {
        assertEquals(Map.of("ms", "2.1.2"), LockFiles.yarn(BERRY, List.of(dep("ms", "^2.0.0", false)), java.util.Set.of("ms")).direct());
        assertEquals(Map.of("left-pad", "1.3.0"),
                LockFiles.yarn(YARN1, List.of(dep("left-pad", "^1.0.0", false)), java.util.Set.of("**/left-pad")).direct());
    }

    @Test
    void yarnFallbackNeverChecksWalked() {
        assertEquals(Map.of(), LockFiles.yarn(BERRY, List.of(dep("mine", "^0.1.0", false))).direct());
    }

    @Test
    void pnpmLockAboveWithoutWorkspaceIgnored(@TempDir Path dir) throws Exception {
        Path x = Files.createDirectories(dir.resolve("examples").resolve("x"));
        Files.writeString(x.resolve("package.json"), "{\"dependencies\": {\"lodash\": \"^4.17.0\"}}");
        Files.writeString(dir.resolve("pnpm-lock.yaml"), PNPM9);
        assertNull(Dependencies.read(x.resolve("package.json")).lock());
    }

    @Test
    void yarnLockAboveNeedsWorkspaces(@TempDir Path dir) throws Exception {
        Path a = Files.createDirectories(dir.resolve("packages").resolve("a"));
        Files.writeString(a.resolve("package.json"), "{\"dependencies\": {\"express\": \"^4.18.0\"}}");
        Files.writeString(dir.resolve("yarn.lock"), YARN1);
        Files.writeString(dir.resolve("package.json"), "{\"name\": \"r\"}");
        assertNull(Dependencies.read(a.resolve("package.json")).lock());
        Files.writeString(dir.resolve("package.json"), "{\"workspaces\": [\"packages/*\"]}");
        assertEquals("yarn.lock", Dependencies.read(a.resolve("package.json")).lock().file());
    }

    @Test
    void uvLockAboveNeedsWorkspace(@TempDir Path dir) throws Exception {
        Path member = Files.createDirectories(dir.resolve("libs").resolve("core"));
        Files.writeString(member.resolve("pyproject.toml"), "[project]\nname = \"core\"\ndependencies = [\"anyio>=4\"]\n");
        Files.writeString(dir.resolve("uv.lock"), UV);
        assertNull(Dependencies.read(member.resolve("pyproject.toml")).lock());
    }

    @Test
    void uvMemberDevGroupsNotWalked() {
        String text = UV + """

                [[package]]
                name = "core"
                version = "0.1.0"
                source = { editable = "libs/core" }
                dependencies = [
                    { name = "six" },
                ]

                [package.dev-dependencies]
                test = [
                    { name = "pluggy" },
                ]
                """;
        LockFiles.Lock lock = LockFiles.uv(text, List.of(dep("core", "", false)));
        assertEquals(List.of(locked("six", "1.16.0", List.of("core"), false)), lock.transitive());
    }

    @Test
    void yarnNoFallbackWithoutResolutions() {
        // a sibling workspace at ^5 isn't in a classic yarn.lock; the registry debug entry is another package's
        assertEquals(Map.of(), LockFiles.yarn(YARN1, List.of(dep("debug", "^5.0.0", false))).direct());
    }

    @Test
    void readYarnResolutionsFromLockFolder(@TempDir Path dir) throws Exception {
        Path a = Files.createDirectories(dir.resolve("packages").resolve("a"));
        Files.writeString(a.resolve("package.json"), "{\"dependencies\": {\"ms\": \"^2.0.0\"}}");
        Files.writeString(dir.resolve("package.json"), "{\"workspaces\": [\"packages/*\"], \"resolutions\": {\"ms\": \"2.1.2\"}}");
        Files.writeString(dir.resolve("yarn.lock"), BERRY);
        assertEquals(Map.of("ms", "2.1.2"), Dependencies.read(a.resolve("package.json")).lock().direct());
    }
}
