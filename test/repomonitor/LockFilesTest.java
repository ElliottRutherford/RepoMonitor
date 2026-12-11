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

class LockFilesTest {

    static Dependencies.Dependency dep(String name, String spec, boolean dev) {
        return new Dependencies.Dependency(name, spec, dev);
    }

    static LockFiles.Locked locked(String name, String version, List<String> via, boolean dev) {
        return new LockFiles.Locked(name, version, via, dev);
    }

    static final String EXPRESS = """
            {"name": "app", "lockfileVersion": 3, "packages": {
              "": {"dependencies": {"express": "^4.18.0"}},
              "node_modules/express": {"version": "4.18.2", "resolved": "https://registry.npmjs.org/express/-/express-4.18.2.tgz",
                                       "dependencies": {"qs": "6.11.0"}},
              "node_modules/qs": {"version": "6.11.0", "resolved": "https://registry.npmjs.org/qs/-/qs-6.11.0.tgz"}
            }}""";

    @Test
    void npmDirectAndTransitive() {
        LockFiles.Lock lock = LockFiles.npm(EXPRESS, List.of(dep("express", "^4.18.0", false)));
        assertEquals("package-lock.json", lock.file());
        assertEquals(Map.of("express", "4.18.2"), lock.direct());
        assertEquals(List.of(locked("qs", "6.11.0", List.of("express"), false)), lock.transitive());
        assertNull(lock.note());
    }

    @Test
    void npmNestedCopyIsTransitive() {
        String text = """
                {"lockfileVersion": 3, "packages": {"": {},
                  "node_modules/lodash": {"version": "4.17.21"},
                  "node_modules/a": {"version": "1.0.0", "dependencies": {"lodash": "4.17.15"}},
                  "node_modules/a/node_modules/lodash": {"version": "4.17.15"}}}""";
        LockFiles.Lock lock = LockFiles.npm(text, List.of(dep("lodash", "^4.17.0", false), dep("a", "^1.0.0", false)));
        assertEquals(Map.of("lodash", "4.17.21", "a", "1.0.0"), lock.direct());
        assertEquals(List.of(locked("lodash", "4.17.15", List.of("a"), false)), lock.transitive());
    }

    @Test
    void npmNodeLookupResolution() {
        String text = """
                {"lockfileVersion": 3, "packages": {"": {},
                  "node_modules/a": {"version": "1.0.0", "dependencies": {"b": "^2"}},
                  "node_modules/a/node_modules/b": {"version": "2.0.0"},
                  "node_modules/b": {"version": "1.0.0"},
                  "node_modules/c": {"version": "1.0.0", "dependencies": {"b": "^1"}}}}""";
        LockFiles.Lock lock = LockFiles.npm(text, List.of(dep("a", "1", false)));
        assertEquals(List.of(locked("b", "2.0.0", List.of("a"), false)), lock.transitive());
    }

    @Test
    void npmDevOnly() {
        String text = """
                {"lockfileVersion": 3, "packages": {"": {},
                  "node_modules/jest": {"version": "29.0.0", "dependencies": {"x": "1", "shared": "1"}},
                  "node_modules/app": {"version": "1.0.0", "dependencies": {"shared": "1"}},
                  "node_modules/x": {"version": "1.0.0"},
                  "node_modules/shared": {"version": "1.0.0"}}}""";
        LockFiles.Lock lock = LockFiles.npm(text, List.of(dep("app", "1", false), dep("jest", "29", true)));
        assertEquals(List.of(locked("shared", "1.0.0", List.of("app", "jest"), false), locked("x", "1.0.0", List.of("jest"), true)),
                lock.transitive().stream().sorted(java.util.Comparator.comparing(LockFiles.Locked::name)).toList());
    }

    @Test
    void npmSkipsLinksAndUnreachable() {
        String text = """
                {"lockfileVersion": 3, "packages": {"": {},
                  "node_modules/a": {"version": "1.0.0", "dependencies": {"mine": "*", "g": "*"}},
                  "node_modules/mine": {"resolved": "packages/mine", "link": true},
                  "packages/mine": {"version": "0.1.0", "dependencies": {"deep": "1"}},
                  "node_modules/deep": {"version": "1.0.0"},
                  "node_modules/g": {"version": "1.0.0", "resolved": "git+ssh://git@github.com/o/g.git#abc"},
                  "node_modules/leftover": {"version": "1.0.0"}}}""";
        LockFiles.Lock lock = LockFiles.npm(text, List.of(dep("a", "1", false)));
        assertEquals(List.of(), lock.transitive());
    }

    @Test
    void npmCycleEnds() {
        String text = """
                {"lockfileVersion": 3, "packages": {"": {},
                  "node_modules/a": {"version": "1.0.0", "dependencies": {"b": "1"}},
                  "node_modules/b": {"version": "1.0.0", "peerDependencies": {"a": "1"}, "dependencies": {"c": "1"}},
                  "node_modules/c": {"version": "1.0.0", "dependencies": {"b": "1"}}}}""";
        LockFiles.Lock lock = LockFiles.npm(text, List.of(dep("a", "1", false)));
        assertEquals(List.of("b", "c"), lock.transitive().stream().map(LockFiles.Locked::name).toList());
    }

    @Test
    void npmLockfileV1Note() {
        LockFiles.Lock lock = LockFiles.npm("{\"lockfileVersion\": 1, \"dependencies\": {}}", List.of());
        assertEquals("package-lock.json is lockfileVersion 1, which isn't read; npm 7 or later writes a newer one", lock.note());
        assertEquals(Map.of(), lock.direct());
    }

    @Test
    void npmGarbledNote() {
        LockFiles.Lock lock = LockFiles.npm("{\"lockfileVersion\": 3, \"packages\": {", List.of());
        assertTrue(lock.note().startsWith("package-lock.json couldn't be read ("), lock.note());
        assertTrue(lock.note().endsWith("); versions from package.json"), lock.note());
        assertTrue(!lock.note().contains("error: "));
    }

    @Test
    void readAttachesLock(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("package.json"), "{\"dependencies\": {\"express\": \"^4.18.0\"}}");
        Files.writeString(dir.resolve("package-lock.json"), EXPRESS);
        assertEquals(Map.of("express", "4.18.2"), Dependencies.read(dir.resolve("package.json")).lock().direct());
    }

    @Test
    void readUsesShrinkwrap(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("package.json"), "{\"dependencies\": {\"express\": \"^4.18.0\"}}");
        Files.writeString(dir.resolve("npm-shrinkwrap.json"), EXPRESS);
        LockFiles.Lock lock = Dependencies.read(dir.resolve("package.json")).lock();
        assertEquals("npm-shrinkwrap.json", lock.file());
        assertEquals(Map.of("express", "4.18.2"), lock.direct());
    }

    @Test
    void readEmptyYarnLockIsANote(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("package.json"), "{\"dependencies\": {\"express\": \"^4.18.0\"}}");
        Files.writeString(dir.resolve("yarn.lock"), "# yarn\n");
        assertEquals("yarn.lock couldn't be read (it lists no packages); versions from package.json",
                Dependencies.read(dir.resolve("package.json")).lock().note());
    }

    @Test
    void readNoLockIsNull(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("package.json"), "{\"dependencies\": {\"express\": \"^4.18.0\"}}");
        assertNull(Dependencies.read(dir.resolve("package.json")).lock());
    }

    static final String REG = "source = \"registry+https://github.com/rust-lang/crates.io-index\"\n";

    @Test
    void cargoDirectFromRootEntry() {
        String text = "version = 3\n\n[[package]]\nname = \"app\"\nversion = \"0.1.0\"\ndependencies = [\n \"serde 1.0.200\",\n \"old\",\n]\n\n"
                + "[[package]]\nname = \"old\"\nversion = \"0.3.0\"\n" + REG + "dependencies = [\"serde 0.9.0\"]\n\n"
                + "[[package]]\nname = \"serde\"\nversion = \"0.9.0\"\n" + REG + "\n"
                + "[[package]]\nname = \"serde\"\nversion = \"1.0.200\"\n" + REG + "checksum = \"abc\"\n";
        LockFiles.Lock lock = LockFiles.cargo(text, "app", List.of(dep("serde", "1", false), dep("old", "0.3", false)));
        assertEquals("Cargo.lock", lock.file());
        assertEquals(Map.of("serde", "1.0.200", "old", "0.3.0"), lock.direct());
        assertEquals(List.of(locked("serde", "0.9.0", List.of("old"), false)), lock.transitive());
    }

    @Test
    void cargoWorkspaceOnlyReachable() {
        String text = "[[package]]\nname = \"app\"\nversion = \"0.1.0\"\ndependencies = [\"rand\"]\n\n"
                + "[[package]]\nname = \"other-member\"\nversion = \"0.1.0\"\ndependencies = [\"tokio\"]\n\n"
                + "[[package]]\nname = \"rand\"\nversion = \"0.8.5\"\n" + REG + "dependencies = [\n \"rand_core\",\n]\n\n"
                + "[[package]]\nname = \"rand_core\"\nversion = \"0.6.4\"\n" + REG + "\n"
                + "[[package]]\nname = \"tokio\"\nversion = \"1.0.0\"\n" + REG;
        LockFiles.Lock lock = LockFiles.cargo(text, "app", List.of(dep("rand", "0.8", false)));
        assertEquals(Map.of("rand", "0.8.5"), lock.direct());
        assertEquals(List.of(locked("rand_core", "0.6.4", List.of("rand"), false)), lock.transitive());
    }

    @Test
    void cargoWithoutRootUsesOnlyVersionAndMatchesUnderscore() {
        String text = "[[package]]\nname = \"serde_json\"\nversion = \"1.0.1\"\n" + REG
                + "dependencies = [\"itoa 1.0.0 (registry+https://github.com/rust-lang/crates.io-index)\"]\n\n"
                + "[[package]]\nname = \"itoa\"\nversion = \"1.0.0\"\n" + REG;
        LockFiles.Lock lock = LockFiles.cargo(text, "", List.of(dep("serde-json", "1", false)));
        assertEquals(Map.of("serde-json", "1.0.1"), lock.direct());
        assertEquals(List.of(locked("itoa", "1.0.0", List.of("serde-json"), false)), lock.transitive());
    }

    @Test
    void readFindsWorkspaceCargoLockAbove(@TempDir Path dir) throws Exception {
        Path member = Files.createDirectories(dir.resolve("crates").resolve("app"));
        Files.writeString(member.resolve("Cargo.toml"), "[package]\nname = \"app\"\n\n[dependencies]\nrand = \"0.8\"\n");
        Files.writeString(dir.resolve("Cargo.toml"), "[workspace]\nmembers = [\"crates/*\"]\n");
        Files.writeString(dir.resolve("Cargo.lock"), "[[package]]\nname = \"app\"\nversion = \"0.1.0\"\ndependencies = [\"rand\"]\n\n"
                + "[[package]]\nname = \"rand\"\nversion = \"0.8.5\"\n" + REG);
        assertEquals(Map.of("rand", "0.8.5"), Dependencies.read(member.resolve("Cargo.toml")).lock().direct());
    }

    static final String COMPOSER = """
            {"packages": [
              {"name": "symfony/console", "version": "v5.4.0", "require": {"php": ">=7.2", "ext-json": "*", "symfony/string": "^5.1"}},
              {"name": "symfony/string", "version": "v5.4.1"},
              {"name": "my/local", "version": "dev-main", "dist": {"type": "path", "url": "../local"}, "require": {"x/y": "1"}}
            ], "packages-dev": [
              {"name": "phpunit/phpunit", "version": "9.6.0", "require": {"sebastian/diff": "^4", "symfony/string": "^5"}},
              {"name": "sebastian/diff", "version": "4.0.5"}
            ]}""";

    @Test
    void composerRequireGraph() {
        LockFiles.Lock lock = LockFiles.composer(COMPOSER, List.of(dep("Symfony/Console", "^5.4", false), dep("phpunit/phpunit", "^9", true)));
        assertEquals("composer.lock", lock.file());
        assertEquals(Map.of("Symfony/Console", "v5.4.0", "phpunit/phpunit", "9.6.0"), lock.direct());
        assertEquals(List.of(locked("symfony/string", "v5.4.1", List.of("Symfony/Console", "phpunit/phpunit"), false),
                locked("sebastian/diff", "4.0.5", List.of("phpunit/phpunit"), true)), lock.transitive());
    }

    @Test
    void composerPathPackageWalkedNotReported() {
        String text = """
                {"packages": [
                  {"name": "my/local", "version": "dev-main", "dist": {"type": "path"}, "require": {"x/y": "1"}},
                  {"name": "x/y", "version": "1.0.0"}], "packages-dev": []}""";
        LockFiles.Lock lock = LockFiles.composer(text, List.of(dep("my/local", "*", false)));
        assertEquals(Map.of(), lock.direct());
        assertEquals(List.of(locked("x/y", "1.0.0", List.of("my/local"), false)), lock.transitive());
    }

    static final String GEMFILE_LOCK = """
            GIT
              remote: https://github.com/o/mine.git
              revision: abc
              specs:
                mine (0.1.0)
                  rack (>= 2)

            GEM
              remote: https://rubygems.org/
              specs:
                actionpack (7.0.4)
                  rack (~> 2.0)
                  nokogiri
                nokogiri (1.16.0-x86_64-linux)
                  racc (~> 1.4)
                nokogiri (1.16.0-arm64-darwin)
                  racc (~> 1.4)
                racc (1.7.3)
                rack (2.2.6)
                rspec (3.12.0)
                  rspec-core (= 3.12.0)
                rspec-core (3.12.0)

            PLATFORMS
              x86_64-linux

            DEPENDENCIES
              actionpack
              mine!
              rspec

            BUNDLED WITH
               2.4.10
            """;

    @Test
    void gemfileSpecsGraph() {
        LockFiles.Lock lock = LockFiles.gemfile(GEMFILE_LOCK,
                List.of(dep("actionpack", "~> 7.0", false), dep("mine", "", false), dep("rspec", "", true)));
        assertEquals("Gemfile.lock", lock.file());
        assertEquals(Map.of("actionpack", "7.0.4", "rspec", "3.12.0"), lock.direct());
        assertEquals(List.of(locked("rack", "2.2.6", List.of("actionpack", "mine"), false),
                locked("nokogiri", "1.16.0", List.of("actionpack"), false),
                locked("racc", "1.7.3", List.of("actionpack"), false),
                locked("rspec-core", "3.12.0", List.of("rspec"), true)), lock.transitive());
    }

    @Test
    void gemfilePlatformSuffixDropped() {
        LockFiles.Lock lock = LockFiles.gemfile(GEMFILE_LOCK, List.of(dep("nokogiri", "", false)));
        assertEquals(Map.of("nokogiri", "1.16.0"), lock.direct());
    }

    static final String PUBSPEC_LOCK = """
            # Generated by pub
            packages:
              async:
                dependency: transitive
                description:
                  name: async
                  url: "https://pub.dev"
                source: hosted
                version: "2.11.0"
              flutter:
                dependency: "direct main"
                description: flutter
                source: sdk
                version: "0.0.0"
              http:
                dependency: "direct main"
                description:
                  name: http
                  url: "https://pub.dev"
                source: hosted
                version: "1.2.0"
              lints:
                dependency: "direct dev"
                description:
                  name: lints
                  url: "https://pub.dev"
                source: hosted
                version: "3.0.0"
              mine:
                dependency: transitive
                description:
                  path: "../mine"
                source: path
                version: "0.1.0"
            sdks:
              dart: ">=3.0.0 <4.0.0"
            """;

    @Test
    void pubspecDirectAndTransitive() {
        LockFiles.Lock lock = LockFiles.pubspec(PUBSPEC_LOCK, List.of(dep("http", "^1.0.0", false), dep("lints", "^3.0.0", true)));
        assertEquals("pubspec.lock", lock.file());
        assertEquals(Map.of("http", "1.2.0", "lints", "3.0.0"), lock.direct());
        assertEquals(List.of(locked("async", "2.11.0", List.of(), false)), lock.transitive());
    }

    static final String POETRY_LOCK = """
            # This file is automatically @generated by Poetry
            [[package]]
            name = "requests"
            version = "2.31.0"
            optional = false
            files = [
                {file = "requests-2.31.0.tar.gz", hash = "sha256:abc"},
            ]

            [package.dependencies]
            certifi = ">=2017.4.17"
            Charset_Normalizer = ">=2,<4"
            urllib3 = {version = ">=1.21.1,<3", optional = true}

            [[package]]
            name = "certifi"
            version = "2023.7.22"

            [[package]]
            name = "charset-normalizer"
            version = "3.3.0"

            [[package]]
            name = "urllib3"
            version = "2.0.7"

            [[package]]
            name = "mine"
            version = "0.1.0"

            [package.source]
            type = "git"
            url = "https://github.com/o/mine.git"

            [metadata]
            lock-version = "2.0"
            """;

    @Test
    void poetryGraph() {
        LockFiles.Lock lock = LockFiles.poetry(POETRY_LOCK, List.of(dep("Requests", "^2.31", false), dep("mine", "", false)));
        assertEquals("poetry.lock", lock.file());
        assertEquals(Map.of("Requests", "2.31.0"), lock.direct());
        assertEquals(List.of(locked("certifi", "2023.7.22", List.of("Requests"), false),
                locked("charset-normalizer", "3.3.0", List.of("Requests"), false),
                locked("urllib3", "2.0.7", List.of("Requests"), false)), lock.transitive());
    }

    @Test
    void poetryIgnoredWithoutToolPoetry(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("pyproject.toml"), "[project]\nname = \"x\"\ndependencies = [\"requests>=2\"]\n");
        Files.writeString(dir.resolve("poetry.lock"), POETRY_LOCK);
        assertNull(Dependencies.read(dir.resolve("pyproject.toml")).lock());
    }

    @Test
    void poetryReadForPoetryProject(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("pyproject.toml"), "[tool.poetry]\nname = \"x\"\n\n[tool.poetry.dependencies]\nrequests = \"^2.31\"\n");
        Files.writeString(dir.resolve("poetry.lock"), POETRY_LOCK);
        assertEquals(Map.of("requests", "2.31.0"), Dependencies.read(dir.resolve("pyproject.toml")).lock().direct());
    }

    @Test
    void readEmptyUvLockIsANote(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("pyproject.toml"), "[project]\nname = \"x\"\ndependencies = [\"requests>=2\"]\n");
        Files.writeString(dir.resolve("uv.lock"), "version = 1\n");
        assertEquals("uv.lock couldn't be read (it has no [[package]] entries); versions from pyproject.toml",
                Dependencies.read(dir.resolve("pyproject.toml")).lock().note());
    }

    @Test
    void pipfileDefaultAndDevelop() {
        String text = """
                {"_meta": {"hash": {}}, "default": {
                   "requests": {"hashes": [], "version": "==2.31.0"},
                   "idna": {"version": "==3.4"},
                   "mine": {"git": "https://github.com/o/mine.git", "ref": "abc"}},
                 "develop": {
                   "pytest": {"version": "==7.4.0"},
                   "pluggy": {"version": "==1.3.0"},
                   "idna": {"version": "==3.4"}}}""";
        LockFiles.Lock lock = LockFiles.pipfile(text, List.of(dep("requests", "*", false), dep("PyTest", "*", true)));
        assertEquals("Pipfile.lock", lock.file());
        assertEquals(Map.of("requests", "2.31.0", "PyTest", "7.4.0"), lock.direct());
        assertEquals(List.of(locked("idna", "3.4", List.of(), false), locked("pluggy", "1.3.0", List.of(), true)), lock.transitive());
    }

    @Test
    void readFindsPipfileLock(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("Pipfile"), "[packages]\nrequests = \"*\"\n");
        Files.writeString(dir.resolve("Pipfile.lock"), "{\"default\": {\"requests\": {\"version\": \"==2.31.0\"}}, \"develop\": {}}");
        assertEquals(Map.of("requests", "2.31.0"), Dependencies.read(dir.resolve("Pipfile")).lock().direct());
    }

    @Test
    void npmSameVersionTwiceListedOnce() {
        String text = """
                {"lockfileVersion": 3, "packages": {"": {},
                  "node_modules/a": {"version": "1.0.0", "dependencies": {"semver": "5"}},
                  "node_modules/b": {"version": "1.0.0", "dependencies": {"semver": "5"}},
                  "node_modules/a/node_modules/semver": {"version": "5.7.1"},
                  "node_modules/b/node_modules/semver": {"version": "5.7.1"}}}""";
        LockFiles.Lock lock = LockFiles.npm(text, List.of(dep("a", "1", false), dep("b", "1", true)));
        assertEquals(List.of(locked("semver", "5.7.1", List.of("a", "b"), false)), lock.transitive());
    }

    @Test
    void npmAliasUsesRealName() {
        String text = """
                {"lockfileVersion": 3, "packages": {"": {},
                  "node_modules/react-17": {"name": "react", "version": "17.0.2", "dependencies": {"sw": "1"}},
                  "node_modules/sw": {"name": "minimist", "version": "1.2.0"}}}""";
        LockFiles.Lock lock = LockFiles.npm(text, List.of(dep("react-17", "npm:react@17", false)));
        assertEquals(Map.of(), lock.direct());   // an alias isn't the package its name says: no locked version under that name
        assertEquals(List.of(locked("minimist", "1.2.0", List.of("react-17"), false)), lock.transitive());
    }

    @Test
    void unopenableLockIsANote(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("package.json"), "{\"dependencies\": {\"express\": \"^4.18.0\"}}");
        Files.writeString(dir.resolve("package-lock.json"), EXPRESS);
        // a byte-range lock: on Windows, reading the file then fails, as while npm is writing it
        try (java.nio.channels.FileChannel ch = java.nio.channels.FileChannel.open(dir.resolve("package-lock.json"),
                java.nio.file.StandardOpenOption.WRITE); java.nio.channels.FileLock held = ch.lock()) {
            org.junit.jupiter.api.Assumptions.assumeTrue(System.getProperty("os.name").startsWith("Windows"), "locks are advisory here");
            Dependencies.Parsed p = Dependencies.read(dir.resolve("package.json"));
            assertEquals(1, p.deps().size());
            assertTrue(p.lock().note().startsWith("package-lock.json couldn't be read ("), p.lock().note());
            assertTrue(p.lock().note().endsWith("); versions from package.json"), p.lock().note());
        }
    }

    @Test
    void cutOffTomlIsANote() {
        String text = "[[package]]\nname = \"app\"\nversion = \"0.1.0\"\ndependencies = [\n \"aho";
        LockFiles.Lock lock = LockFiles.read("Cargo.lock", "Cargo.toml", t -> LockFiles.cargo(t, "app", List.of()), text);
        assertEquals("Cargo.lock couldn't be read (it ends in the middle of a value); versions from Cargo.toml", lock.note());
    }

    @Test
    void stackOverflowIsANote() {
        LockFiles.Lock lock = LockFiles.read("package-lock.json", "package.json", t -> { throw new StackOverflowError(); }, "{}");
        assertEquals("package-lock.json couldn't be read (it is nested too deeply); versions from package.json", lock.note());
    }

    @Test
    void cutOffGemfileLockIsANote() {
        String text = "GEM\n  remote: https://rubygems.org/\n  specs:\n    rack (3.0.8)\n    rails (7.1.0)\n      rack (>= 2)\n";
        LockFiles.Lock lock = LockFiles.read("Gemfile.lock", "Gemfile", t -> LockFiles.gemfile(t, List.of()), text);
        assertEquals("Gemfile.lock couldn't be read (it ends early); versions from Gemfile", lock.note());
    }

    static final String VIRTUAL = "version = 3\n\n"
            + "[[package]]\nname = \"a\"\nversion = \"0.1.0\"\ndependencies = [\"serde 1.0.200\"]\n\n"
            + "[[package]]\nname = \"b\"\nversion = \"0.1.0\"\ndependencies = [\"log\"]\n\n"
            + "[[package]]\nname = \"log\"\nversion = \"0.4.20\"\n" + REG + "dependencies = [\"serde 0.9.0\"]\n\n"
            + "[[package]]\nname = \"serde\"\nversion = \"0.9.0\"\n" + REG + "\n"
            + "[[package]]\nname = \"serde\"\nversion = \"1.0.200\"\n" + REG;

    @Test
    void cargoVirtualWorkspaceOneVersionNamed() {
        LockFiles.Lock lock = LockFiles.cargo(VIRTUAL, null, List.of(dep("serde", "1", false)));
        assertEquals(Map.of("serde", "1.0.200"), lock.direct());
    }

    @Test
    void cargoVirtualWorkspaceTwoVersionsNamed() {
        String text = VIRTUAL.replace("dependencies = [\"log\"]", "dependencies = [\"log\", \"serde 0.9.0\"]");
        LockFiles.Lock lock = LockFiles.cargo(text, null, List.of(dep("serde", "1", false)));
        assertEquals(Map.of(), lock.direct());
    }

    @Test
    void cargoLockAboveInPackageAndWorkspaceRoot(@TempDir Path dir) throws Exception {
        Path core = Files.createDirectories(dir.resolve("crates").resolve("core"));
        Files.writeString(core.resolve("Cargo.toml"), "[package]\nname = \"core\"\n\n[dependencies]\nrand = \"0.8\"\n");
        Files.writeString(dir.resolve("Cargo.toml"), "[package]\nname = \"app\"\n\n[workspace]\nmembers = [\"crates/core\"]\n");
        Files.writeString(dir.resolve("Cargo.lock"), "[[package]]\nname = \"core\"\nversion = \"0.1.0\"\ndependencies = [\"rand\"]\n\n"
                + "[[package]]\nname = \"rand\"\nversion = \"0.8.5\"\n" + REG);
        assertEquals("Cargo.lock", Dependencies.read(core.resolve("Cargo.toml")).lock().file());
    }

    @Test
    void cargoLockAboveWithoutWorkspaceIgnored(@TempDir Path dir) throws Exception {
        Path core = Files.createDirectories(dir.resolve("examples").resolve("core"));
        Files.writeString(core.resolve("Cargo.toml"), "[package]\nname = \"core\"\n\n[dependencies]\nrand = \"0.8\"\n");
        Files.writeString(dir.resolve("Cargo.toml"), "[package]\nname = \"app\"\n");
        Files.writeString(dir.resolve("Cargo.lock"), "[[package]]\nname = \"rand\"\nversion = \"0.8.5\"\n" + REG);
        assertNull(Dependencies.read(core.resolve("Cargo.toml")).lock());
    }
}
