package repomonitor;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static repomonitor.PythonFilesTest.names;
import static repomonitor.PythonFilesTest.unread;

class DartFilesTest {

    private static String spec(Dependencies.Parsed p, String name) {
        return p.deps().stream().filter(d -> d.name().equals(name)).findFirst().orElseThrow().spec();
    }

    @Test
    void plainVersionsAndDev() {
        Dependencies.Parsed p = DartFiles.parse("""
                name: app
                dependencies:
                  http: ^1.2.0
                  path: any
                  collection:
                dev_dependencies:
                  lints: ^5.0.0
                """);
        assertEquals("pub", p.ecosystem());
        assertEquals(List.of("http", "path", "collection", "lints(dev)"), names(p));   // "path" is a package here
        assertEquals("^1.2.0", spec(p, "http"));
        assertEquals("any", spec(p, "path"));
        assertEquals("", spec(p, "collection"));
        assertEquals(List.of(), unread(p));
    }

    @Test
    void sdkEntriesSkipped() {
        Dependencies.Parsed p = DartFiles.parse("""
                dependencies:
                  flutter:
                    sdk: flutter
                  flutter_localizations: {sdk: flutter}
                  provider: ^6.1.0
                dev_dependencies:
                  flutter_test:
                    sdk: flutter
                """);
        assertEquals(List.of("provider"), names(p));
        assertEquals(List.of(), unread(p));
    }

    @Test
    void gitEntries() {
        Dependencies.Parsed p = DartFiles.parse("""
                dependencies:
                  a: {git: https://github.com/o/a.git}
                  b:
                    git:
                      url: https://github.com/o/b
                      ref: main
                      path: pkgs/b
                  c:
                    git: https://gitlab.com/o/c
                """);
        assertEquals(List.of("a", "b"), names(p));
        assertEquals("https://github.com/o/a.git", spec(p, "a"));
        assertEquals("https://github.com/o/b", spec(p, "b"));
        assertEquals(List.of("c -> " + NpmRegistry.NON_REGISTRY), unread(p));
    }

    @Test
    void pathAndHosted() {
        Dependencies.Parsed p = DartFiles.parse("""
                dependencies:
                  d: {path: ../d}
                  e:
                    hosted: https://my.server
                    version: ^1.0.0
                  e2:
                    hosted:
                      name: e2
                      url: https://other.server/pub
                    version: ^1.0.0
                  f: {hosted: https://pub.dev, version: ^2.0.0}
                """);
        assertEquals(List.of("f"), names(p));
        assertEquals("^2.0.0", spec(p, "f"));
        assertEquals(List.of("d -> " + NpmRegistry.NON_REGISTRY, "e -> not on pub.dev (hosted at my.server)",
                "e2 -> not on pub.dev (hosted at other.server)"), unread(p));
    }

    @Test
    void nestedVersion() {
        Dependencies.Parsed p = DartFiles.parse("dependencies:\n  g:\n    version: ^3.0.0\n");
        assertEquals(List.of("g"), names(p));
        assertEquals("^3.0.0", spec(p, "g"));
    }

    @Test
    void commentsQuotesTabsAndSectionEnds() {
        String text = String.join("\r\n",
                "# my app",
                "environment:",
                "    sdk: ^3.5.0",
                "",
                "dependencies:   # runtime",
                "    \"http\": \"^1.0.0\"   # quoted",
                "    # a comment line",
                "",
                "    intl: '>=0.19.0 <0.21.0'",
                "    url: https://example.com/#not-a-comment",
                "dev_dependencies:",
                "\tmockito: ^5.4.0",
                "flutter:",
                "    uses-material-design: true",
                "    assets:",
                "      - images/",
                "");
        Dependencies.Parsed p = DartFiles.parse(text);
        assertEquals(List.of("http", "intl", "url", "mockito(dev)"), names(p));
        assertEquals("^1.0.0", spec(p, "http"));
        assertEquals(">=0.19.0 <0.21.0", spec(p, "intl"));
        assertEquals(List.of(), unread(p));
    }

    @Test
    void overridesIgnored() {
        Dependencies.Parsed p = DartFiles.parse("dependency_overrides:\n  x: 1.0.0\n");
        assertEquals(List.of(), names(p));
        assertEquals(List.of(), unread(p));
    }

    @Test
    void notYaml() {
        Dependencies.Parsed p = DartFiles.parse("just some text\n");
        assertEquals(List.of(), names(p));
        assertEquals(List.of(), unread(p));
    }
    @Test
    void inlineTopLevelSection() {
        Dependencies.Parsed p = DartFiles.parse("dependencies: { http: ^1.0.0, a: {git: https://github.com/o/a} }\ndev_dependencies: {}\n");
        assertEquals(List.of("http", "a"), names(p));
        assertEquals("^1.0.0", spec(p, "http"));
        assertEquals("https://github.com/o/a", spec(p, "a"));
    }

    @Test
    void multiLineInlineEntry() {
        Dependencies.Parsed p = DartFiles.parse("""
                dependencies:
                  a: {
                      git: https://github.com/o/a,
                      version: ^1.0.0 }
                  b: ^2.0.0
                """);
        assertEquals(List.of("a", "b"), names(p));
        assertEquals("https://github.com/o/a", spec(p, "a"));
    }

    @Test
    void hostedWithoutUrlIsPubDev() {
        Dependencies.Parsed p = DartFiles.parse("""
                dependencies:
                  a:
                    hosted: a
                    version: ^1.0.0
                  b: {hosted: {name: b}, version: ^2.0.0}
                """);
        assertEquals(List.of("a", "b"), names(p));
        assertEquals(List.of(), unread(p));
    }
    @Test
    void nullAndTildeMeanNoVersion() {
        Dependencies.Parsed p = DartFiles.parse("dependencies:\n  a: null\n  b: ~\n  c: {version: null}\n");
        assertEquals(List.of("a", "b", "c"), names(p));
        assertEquals("", spec(p, "a"));
        assertEquals("", spec(p, "b"));
        assertEquals("", spec(p, "c"));
    }

    @Test
    void listEntriesGoToUnread() {
        Dependencies.Parsed p = DartFiles.parse("dependencies:\n  - http\n  - path: ^1.0.0\n");
        assertEquals(List.of(), names(p));
        assertEquals(List.of("http -> " + DartFiles.UNREADABLE, "path -> " + DartFiles.UNREADABLE), unread(p));
    }
}
