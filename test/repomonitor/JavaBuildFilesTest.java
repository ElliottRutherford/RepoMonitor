package repomonitor;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Reading pom.xml, Gradle build files and version catalogs as text. */
class JavaBuildFilesTest {

    static Dependencies.Dependency dep(String name, String spec, boolean dev) {
        return new Dependencies.Dependency(name, spec, dev);
    }

    static List<String> names(Dependencies.Parsed p) {
        return p.deps().stream().map(d -> d.name() + (d.dev() ? "(dev)" : "")).toList();
    }

    // ---------- pom.xml ----------

    @Test
    void pomReadsDependenciesWithScopes() {
        Dependencies.Parsed p = JavaBuildFiles.pom("""
                <project>
                  <dependencies>
                    <dependency><groupId>org.a</groupId><artifactId>x</artifactId><version>1.0</version></dependency>
                    <dependency><groupId>org.b</groupId><artifactId>y</artifactId><scope>test</scope></dependency>
                    <dependency>
                      <groupId> org.c </groupId>
                      <artifactId>z</artifactId>
                      <version>2</version>
                      <scope>runtime</scope>
                    </dependency>
                  </dependencies>
                </project>""");
        assertEquals("maven", p.ecosystem());
        assertEquals(List.of(dep("org.a:x", "1.0", false), dep("org.b:y", "", true), dep("org.c:z", "2", false)), p.deps());
        assertTrue(p.unread().isEmpty());
    }

    @Test
    void pomIgnoresManagementAndPlugins() {
        Dependencies.Parsed p = JavaBuildFiles.pom("""
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                  <dependencyManagement><dependencies>
                    <dependency><groupId>org.m</groupId><artifactId>managed</artifactId></dependency>
                  </dependencies></dependencyManagement>
                  <build><plugins><plugin>
                    <groupId>org.p</groupId><artifactId>plugin</artifactId>
                    <dependencies><dependency><groupId>org.p</groupId><artifactId>plugin-dep</artifactId></dependency></dependencies>
                  </plugin></plugins></build>
                  <dependencies>
                    <dependency><groupId>org.real</groupId><artifactId>one</artifactId></dependency>
                  </dependencies>
                </project>""");
        assertEquals(List.of("org.real:one"), names(p));
    }

    @Test
    void pomNameFromVariable() {
        Dependencies.Parsed p = JavaBuildFiles.pom("""
                <project><dependencies>
                  <dependency><groupId>${project.groupId}</groupId><artifactId>x</artifactId></dependency>
                </dependencies></project>""");
        assertTrue(p.deps().isEmpty());
        assertEquals(List.of(new Dependencies.Unmapped(dep("${project.groupId}:x", "", false), "name set by a variable")),
                p.unread());
    }

    @Test
    void pomRejectsExternalEntities() {
        String xxe = """
                <?xml version="1.0"?>
                <!DOCTYPE project [<!ENTITY e SYSTEM "file:///C:/Windows/win.ini">]>
                <project><dependencies>
                  <dependency><groupId>&e;</groupId><artifactId>x</artifactId></dependency>
                </dependencies></project>""";
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> JavaBuildFiles.pom(xxe));
        assertTrue(e.getMessage().startsWith("Not a valid pom.xml"), e.getMessage());
    }

    @Test
    void pomWithNoDependencies() {
        Dependencies.Parsed p = JavaBuildFiles.pom("<project/>");
        assertTrue(p.deps().isEmpty());
        assertTrue(p.unread().isEmpty());
    }

    @Test
    void pomThatIsNotXml() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> JavaBuildFiles.pom("{ nope"));
        assertTrue(e.getMessage().startsWith("Not a valid pom.xml"), e.getMessage());
    }
}
