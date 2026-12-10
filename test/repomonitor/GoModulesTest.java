package repomonitor;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Reading go.mod and finding each module's GitHub repo. */
class GoModulesTest {

    private static List<String> names(Dependencies.Parsed p) {
        return p.deps().stream().map(Dependencies.Dependency::name).toList();
    }

    @Test
    void readsRequireLinesAndBlocks() {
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
        assertEquals(List.of("github.com/spf13/cobra", "golang.org/x/net", "go.uber.org/zap"), names(p));
        assertEquals("v1.8.0", p.deps().get(0).spec());
        assertEquals(List.of(), p.unread());
    }

    @Test
    void replaceDirectives() {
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
        assertEquals(List.of("github.com/a/new", "gitlab.com/b/fork"), names(p));
        assertEquals("v1.3.0", p.deps().get(1).spec());
        assertEquals(List.of("github.com/c/local: replaced by a local folder"),
                p.unread().stream().map(u -> u.dependency().name() + ": " + u.reason()).toList());
    }
}
