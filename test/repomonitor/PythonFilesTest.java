package repomonitor;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Reading requirements*.txt and pyproject.toml as text. */
class PythonFilesTest {

    static List<String> names(Dependencies.Parsed p) {
        return p.deps().stream().map(d -> d.name() + (d.dev() ? "(dev)" : "")).toList();
    }

    static List<String> unread(Dependencies.Parsed p) {
        return p.unread().stream().map(u -> u.dependency().name() + " -> " + u.reason()).toList();
    }

    // ---------- requirements.txt ----------

    @Test
    void requirementsBasics() {
        Dependencies.Parsed p = PythonFiles.requirements("""
                # web
                Django>=4.2,<5
                requests[socks]>=2 ; python_version<"3.12" --hash=sha256:ab
                numpy==1.26.0  # pinned
                Flask_Login
                pandas \\
                    >=2.0

                urllib3~=2.0
                """, false);
        assertEquals("pypi", p.ecosystem());
        assertEquals(List.of("Django", "requests", "numpy", "Flask_Login", "pandas", "urllib3"), names(p));
        assertEquals(">=4.2,<5", p.deps().get(0).spec());
        assertEquals(List.of(), unread(p));
    }

    @Test
    void requirementsUrlsAndPaths() {
        Dependencies.Parsed p = PythonFiles.requirements("""
                git+https://github.com/psf/black@24.1.0#egg=black
                -e git+https://github.com/o/editable.git#egg=editable
                mylib @ git+https://github.com/o/mylib.git@main
                https://example.com/pkgs/thing-1.0.tar.gz
                .
                ./libs/local
                file:///tmp/x.whl
                """, false);
        assertEquals(List.of("black", "editable", "mylib"), names(p));
        assertEquals("git+https://github.com/psf/black@24.1.0#egg=black", p.deps().get(0).spec());
        assertEquals(List.of(
                "thing-1.0.tar.gz -> " + NpmRegistry.NON_REGISTRY,
                ". -> " + NpmRegistry.NON_REGISTRY,
                "./libs/local -> " + NpmRegistry.NON_REGISTRY,
                "file:///tmp/x.whl -> " + NpmRegistry.NON_REGISTRY), unread(p));
    }

    @Test
    void requirementsIncludesAndOptions() {
        Dependencies.Parsed p = PythonFiles.requirements("""
                -i https://pypi.example.com/simple
                --extra-index-url https://other.example.com
                --find-links ./wheels
                -r base.txt
                --requirement=more.txt
                -c constraints.txt
                attrs
                """, false);
        assertEquals(List.of("attrs"), names(p));
        assertEquals(List.of(
                "-r base.txt -> included file, not read (load it on its own)",
                "--requirement=more.txt -> included file, not read (load it on its own)",
                "-c constraints.txt -> included file, not read (load it on its own)"), unread(p));
    }

    @Test
    void requirementsDevFlag() {
        assertEquals(List.of("pytest(dev)"), names(PythonFiles.requirements("pytest>=8\n", true)));
    }

    @Test
    void normalizeLikePyPI() {
        assertEquals("flask-login", PythonFiles.normalize("Flask_Login"));
        assertEquals("flask-login", PythonFiles.normalize("flask.login"));
        assertEquals("a-b", PythonFiles.normalize("A__-.B"));
    }
}
