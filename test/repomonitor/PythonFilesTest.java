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

    // ---------- pyproject.toml ----------

    @Test
    void pyprojectPep621() {
        Dependencies.Parsed p = PythonFiles.pyproject("""
                [build-system]
                requires = ["setuptools>=61"]

                [project]
                name = "demo"
                dependencies = [
                    "httpx>=0.27",   # client
                    'rich[jupyter]; python_version >= "3.9"',
                    # "commented>=1",
                    "pydantic",
                ]

                [project.optional-dependencies]
                test = ["pytest>=8", "coverage"]
                postgres = ["psycopg[binary]"]
                docs = [
                  "mkdocs",
                ]

                [tool.ruff]
                line-length = 100
                """);
        assertEquals("pypi", p.ecosystem());
        assertEquals(List.of("httpx", "rich", "pydantic", "pytest(dev)", "coverage(dev)", "psycopg", "mkdocs(dev)"),
                names(p));
        assertEquals(List.of(), unread(p));
    }

    @Test
    void pyprojectDependencyGroups() {
        Dependencies.Parsed p = PythonFiles.pyproject("""
                [project]
                dependencies = ["click"]

                [dependency-groups]
                lint = ["ruff"]
                all = [{include-group = "lint"}, "mypy>=1"]
                """);
        assertEquals(List.of("click", "ruff(dev)", "mypy(dev)"), names(p));
        assertEquals(List.of(), unread(p));
    }

    @Test
    void pyprojectPoetry() {
        Dependencies.Parsed p = PythonFiles.pyproject("""
                [tool.poetry]
                name = "demo"

                [tool.poetry.dependencies]
                python = "^3.11"
                fastapi = "^0.110"
                SQLAlchemy = { version = "^2.0", extras = ["asyncio"] }
                mylib = { git = "https://github.com/o/mylib.git", tag = "v1" }
                local = { path = "../lib", develop = true }

                [tool.poetry.dev-dependencies]
                black = "^24"

                [tool.poetry.group.test.dependencies]
                pytest = "^8"

                [tool.poetry.group.main.dependencies]
                uvicorn = "*"
                """);
        assertEquals(List.of("fastapi", "SQLAlchemy", "mylib", "black(dev)", "pytest(dev)", "uvicorn"), names(p));
        assertEquals("https://github.com/o/mylib.git", p.deps().get(2).spec());
        assertEquals(List.of("local -> " + NpmRegistry.NON_REGISTRY), unread(p));
    }

    @Test
    void pyprojectArrayOfTablesEndsTheSection() {
        Dependencies.Parsed p = PythonFiles.pyproject("""
                [tool.poetry.dependencies]
                requests = "^2"

                [[tool.poetry.source]]
                name = "private"
                url = "https://pypi.example.com/simple"
                priority = "supplemental"
                """);
        assertEquals(List.of("requests"), names(p));
        assertEquals(List.of(), unread(p));
    }

    // ---------- Pipfile ----------

    @Test
    void pipfile() {
        Dependencies.Parsed p = PythonFiles.pipfile("""
                [[source]]
                url = "https://pypi.org/simple"
                verify_ssl = true
                name = "pypi"

                [packages]
                requests = "*"
                "Flask-Login" = ">=0.6"
                django = {version = ">=4.2", extras = ["argon2"]}
                mylib = {git = "https://github.com/o/mylib.git", ref = "main"}
                local = {path = "./lib", editable = true}
                wheel-file = {file = "https://example.com/x-1.0.whl"}

                [dev-packages]
                pytest = "*"

                [requires]
                python_version = "3.12"

                [scripts]
                serve = "python manage.py runserver"
                """);
        assertEquals("pypi", p.ecosystem());
        assertEquals(List.of("requests", "Flask-Login", "django", "mylib", "pytest(dev)"), names(p));
        assertEquals(">=0.6", p.deps().get(1).spec());
        assertEquals(List.of("local -> " + NpmRegistry.NON_REGISTRY, "wheel-file -> " + NpmRegistry.NON_REGISTRY),
                unread(p));
    }

    @Test
    void pyprojectIgnoresPipfileTables() {
        assertEquals(List.of(), names(PythonFiles.pyproject("[packages]\nrequests = \"*\"\n")));
    }

    @Test
    void normalizeLikePyPI() {
        assertEquals("flask-login", PythonFiles.normalize("Flask_Login"));
        assertEquals("flask-login", PythonFiles.normalize("flask.login"));
        assertEquals("a-b", PythonFiles.normalize("A__-.B"));
    }
}
