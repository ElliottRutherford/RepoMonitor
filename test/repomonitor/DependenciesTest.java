package repomonitor;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** Picking a reader by file name, and the shared lookup loop. */
class DependenciesTest {

    static Dependencies.Dependency dep(String name, String spec, boolean dev) {
        return new Dependencies.Dependency(name, spec, dev);
    }

    @Test
    void unsupportedFileName(@TempDir Path dir) throws Exception {
        Path f = dir.resolve("setup.py");
        Files.writeString(f, "x");
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> Dependencies.read(f));
        assertEquals("Not a supported build file (use package.json, requirements.txt, pyproject.toml, Pipfile, pom.xml, "
                + "build.gradle(.kts), libs.versions.toml, go.mod, Cargo.toml, Gemfile, composer.json, *.csproj, packages.config or pubspec.yaml)", e.getMessage());
    }

    @Test
    void ignoresAByteOrderMark(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("requirements.txt"), "﻿requests==2.0\n");
        assertEquals(List.of(dep("requests", "==2.0", false)), Dependencies.read(dir.resolve("requirements.txt")).deps());
    }

    @Test
    void otherRequirementsFileNames(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("dev-requirements.txt"), "pytest\n");
        Files.writeString(dir.resolve("prod_requirements.txt"), "flask\n");
        assertEquals(List.of(dep("pytest", "", true)), Dependencies.read(dir.resolve("dev-requirements.txt")).deps());
        assertEquals(List.of(dep("flask", "", false)), Dependencies.read(dir.resolve("prod_requirements.txt")).deps());
    }

    @Test
    void dispatchesPipfile(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("Pipfile"), "[packages]\nrequests = \"*\"\n[dev-packages]\npytest = \"*\"\n");
        assertEquals(new Dependencies.Parsed("pypi", List.of(dep("requests", "*", false), dep("pytest", "*", true)),
                List.of()), Dependencies.read(dir.resolve("Pipfile")));
        Files.writeString(dir.resolve("Pipfile.lock"), "{}");
        assertThrows(IllegalArgumentException.class, () -> Dependencies.read(dir.resolve("Pipfile.lock")));
    }

    @Test
    void newNamesComparesByKey() {
        Dependencies.Parsed base = new Dependencies.Parsed("pypi", List.of(dep("Flask_Login", "", false)),
                List.of(new Dependencies.Unmapped(dep("local", "", false), "x")));
        Dependencies.Parsed now = new Dependencies.Parsed("pypi",
                List.of(dep("flask-login", "", false), dep("httpx", "", false)),
                List.of(new Dependencies.Unmapped(dep("local", "", false), "x"),
                        new Dependencies.Unmapped(dep("other", "", false), "x")));
        assertEquals(java.util.Set.of("httpx", "other"), Dependencies.newNames(now, base));

        Dependencies.Parsed mavenBase = new Dependencies.Parsed("maven", List.of(dep("Org.A:X", "", false)), List.of());
        Dependencies.Parsed mavenNow = new Dependencies.Parsed("maven", List.of(dep("org.a:x", "", false)), List.of());
        assertEquals(java.util.Set.of(), Dependencies.newNames(mavenNow, mavenBase));
    }

    @Test
    void cargoNamesCompareUnderscoreAndDash() {
        Dependencies.Parsed now = new Dependencies.Parsed("cargo", List.of(dep("serde-json", "1", false)), List.of());
        Dependencies.Parsed base = new Dependencies.Parsed("cargo", List.of(dep("serde_json", "1", false)), List.of());
        assertEquals(java.util.Set.of(), Dependencies.newNames(now, base));
    }

    @Test
    void dispatchesDotNet(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("Directory.Packages.props"),
                "<Project><ItemGroup><PackageVersion Include=\"Serilog\" Version=\"4.1.0\" /></ItemGroup></Project>");
        Path app = Files.createDirectories(dir.resolve("src").resolve("App"));
        Files.writeString(app.resolve("App.csproj"),
                "<Project Sdk=\"Microsoft.NET.Sdk\"><ItemGroup><PackageReference Include=\"Serilog\" /></ItemGroup></Project>");
        Files.writeString(dir.resolve("packages.config"), "<packages><package id=\"jQuery\" version=\"3.7.1\" /></packages>");
        assertEquals(new Dependencies.Parsed("nuget", List.of(dep("Serilog", "4.1.0", false)), List.of()),
                Dependencies.read(app.resolve("App.csproj")));
        assertEquals(new Dependencies.Parsed("nuget", List.of(dep("jQuery", "3.7.1", false)), List.of()),
                Dependencies.read(dir.resolve("packages.config")));
        assertEquals("package", Dependencies.noun("nuget", 1));
        assertEquals("packages", Dependencies.noun("nuget", 2));
    }

    @Test
    void dispatchesPhp(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("composer.json"), "{\"require\": {\"monolog/monolog\": \"^3\"}}");
        Dependencies.Parsed p = Dependencies.read(dir.resolve("composer.json"));
        assertEquals(new Dependencies.Parsed("packagist", List.of(dep("monolog/monolog", "^3", false)), List.of()), p);
        assertEquals("package", Dependencies.noun("packagist", 1));
        assertEquals("packages", Dependencies.noun("packagist", 2));
    }

    @Test
    void dispatchesDart(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("pubspec.yaml"), "name: app\ndependencies:\n  http: ^1.2.0\n");
        Dependencies.Parsed p = Dependencies.read(dir.resolve("pubspec.yaml"));
        assertEquals(new Dependencies.Parsed("pub", List.of(dep("http", "^1.2.0", false)), List.of()), p);
        assertEquals("package", Dependencies.noun("pub", 1));
        assertEquals("packages", Dependencies.noun("pub", 2));
    }

    @Test
    void dispatchesRuby(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("Gemfile"), "gem \"rails\", \"~> 8.0\"\n");
        Dependencies.Parsed p = Dependencies.read(dir.resolve("Gemfile"));
        assertEquals(new Dependencies.Parsed("rubygems", List.of(dep("rails", "~> 8.0", false)), List.of()), p);
        assertEquals("gem", Dependencies.noun("rubygems", 1));
        assertEquals("gems", Dependencies.noun("rubygems", 2));
    }

    @Test
    void dispatchesCargo(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("Cargo.toml"), "[dependencies]\nserde = \"1\"\n");
        Dependencies.Parsed p = Dependencies.read(dir.resolve("Cargo.toml"));
        assertEquals(new Dependencies.Parsed("cargo", List.of(dep("serde", "1", false)), List.of()), p);
        assertEquals("crate", Dependencies.noun("cargo", 1));
        assertEquals("crates", Dependencies.noun("cargo", 2));
    }

    @Test
    void dispatchesGo(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("go.mod"), "module m\n\nrequire github.com/spf13/cobra v1.8.0\n");
        Dependencies.Parsed p = Dependencies.read(dir.resolve("go.mod"));
        assertEquals(new Dependencies.Parsed("go", List.of(dep("github.com/spf13/cobra", "v1.8.0", false)), List.of()), p);
        assertEquals("module", Dependencies.noun("go", 1));
        assertEquals("modules", Dependencies.noun("go", 2));
    }

    @Test
    void dispatchesPython(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("Requirements-Dev.txt"), "pytest\n");
        Files.writeString(dir.resolve("requirements.txt"), "flask\n");
        Files.writeString(dir.resolve("pyproject.toml"), "[project]\ndependencies = [\"httpx\"]\n");
        Dependencies.Parsed dev = Dependencies.read(dir.resolve("Requirements-Dev.txt"));
        assertEquals(new Dependencies.Parsed("pypi", List.of(dep("pytest", "", true)), List.of()), dev);
        assertEquals(List.of(dep("flask", "", false)), Dependencies.read(dir.resolve("requirements.txt")).deps());
        assertEquals("pypi", Dependencies.read(dir.resolve("pyproject.toml")).ecosystem());
        assertEquals("packages", Dependencies.noun("pypi", 2));
    }

    @Test
    void unreadComeFirst() throws Exception {
        Dependencies.Unmapped x = new Dependencies.Unmapped(dep("x", "", false), "r");
        Dependencies.Mapping m = Dependencies.map(List.of(dep("a", "1", false)), List.of(x),
                d -> Dependencies.Resolution.none("q"));
        assertEquals(List.of(x, new Dependencies.Unmapped(dep("a", "1", false), "q")), m.unmapped());
        assertEquals(2, m.packageCount());
    }

    @Test
    void reportsEachFinishedLookupIncludingFailures() throws Exception {
        List<Integer> done = new java.util.concurrent.CopyOnWriteArrayList<>();
        List<Dependencies.Dependency> deps = new java.util.ArrayList<>();
        for (int i = 0; i < 20; i++) deps.add(dep("d" + i, "1", false));
        Dependencies.map(deps, List.of(), d -> {
            if (d.name().equals("d3")) throw new IllegalStateException("kaput");
            return Dependencies.Resolution.repo("o/" + d.name());
        }, done::add);
        assertEquals(20, done.size());
        assertEquals(java.util.stream.IntStream.rangeClosed(1, 20).boxed().toList(), done.stream().sorted().toList());
    }

    @Test
    void anUnexpectedExceptionOnlyAffectsItsDependency() throws Exception {
        Dependencies.Mapping m = Dependencies.map(List.of(dep("boom", "1", false), dep("ok", "1", false)), List.of(),
                d -> {
                    if (d.name().equals("boom")) throw new IllegalStateException("kaput");
                    return Dependencies.Resolution.repo("o/ok");
                });
        assertEquals(List.of("o/ok"), List.copyOf(m.repos().keySet()));
        assertEquals("lookup error: kaput", m.unmapped().get(0).reason());
    }

    @Test
    void dispatchesByFileName(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("package.json"), "{\"dependencies\":{\"a\":\"1\"}}");
        Files.writeString(dir.resolve("POM.xml"), "<project><dependencies><dependency><groupId>g</groupId>"
                + "<artifactId>p</artifactId></dependency></dependencies></project>");
        Files.writeString(dir.resolve("build.gradle"), "dependencies { implementation 'g:groovy:1' }");
        Files.writeString(dir.resolve("libs.versions.toml"), "[libraries]\nt = \"g:toml:1\"\n");
        assertEquals(new Dependencies.Parsed("npm", List.of(dep("a", "1", false)), List.of()),
                Dependencies.read(dir.resolve("package.json")));
        assertEquals(List.of("g:p"), names(Dependencies.read(dir.resolve("POM.xml"))));
        assertEquals(List.of("g:groovy"), names(Dependencies.read(dir.resolve("build.gradle"))));
        assertEquals(List.of("g:toml"), names(Dependencies.read(dir.resolve("libs.versions.toml"))));
        assertEquals("maven", Dependencies.read(dir.resolve("build.gradle")).ecosystem());
    }

    @Test
    void gradleFindsTheCatalogInAParentFolder(@TempDir Path dir) throws Exception {
        Files.createDirectories(dir.resolve("gradle"));
        Files.writeString(dir.resolve("gradle/libs.versions.toml"), "[libraries]\nfoo-bar = { module = \"g:foo\" }\n");
        Path build = dir.resolve("app/build.gradle.kts");
        Files.createDirectories(build.getParent());
        Files.writeString(build, "dependencies {\n implementation(libs.foo.bar)\n}");
        assertEquals(List.of("g:foo"), names(Dependencies.read(build)));
    }

    @Test
    void catalogThatIsNotUtf8(@TempDir Path dir) throws Exception {
        Files.createDirectories(dir.resolve("gradle"));
        Files.writeString(dir.resolve("gradle/libs.versions.toml"), "[libraries]\na = \"g:a:1\"\n", StandardCharsets.UTF_16);
        Files.writeString(dir.resolve("build.gradle"), "dependencies { implementation 'g:x:1' }");
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> Dependencies.read(dir.resolve("build.gradle")));
        assertEquals("Not a valid libs.versions.toml: it isn't UTF-8 text (save it as UTF-8)", e.getMessage());
    }

    static List<String> names(Dependencies.Parsed p) {
        return p.deps().stream().map(Dependencies.Dependency::name).toList();
    }

    @Test
    void readExplainsFilesThatAreNotUtf8(@TempDir Path dir) throws Exception {
        Path utf16 = dir.resolve("package.json");
        Files.writeString(utf16, "{\"dependencies\":{\"a\":\"1\"}}", StandardCharsets.UTF_16);
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> Dependencies.read(utf16));
        assertEquals("Not a valid package.json: it isn't UTF-8 text (save it as UTF-8)", e.getMessage());

        Path ok = dir.resolve("sub").resolve("package.json");
        Files.createDirectories(ok.getParent());
        Files.writeString(ok, "{\"dependencies\":{\"a\":\"1\"}}");
        assertEquals(new Dependencies.Parsed("npm", List.of(dep("a", "1", false)), List.of()), Dependencies.read(ok));
    }
}
