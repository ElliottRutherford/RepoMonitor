package repomonitor;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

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
    void pomFillsInItsOwnGroupId() {
        Dependencies.Parsed own = JavaBuildFiles.pom("""
                <project><groupId>org.me</groupId><dependencies>
                  <dependency><groupId>${project.groupId}</groupId><artifactId>core</artifactId></dependency>
                  <dependency><groupId>${pom.groupId}</groupId><artifactId>util</artifactId></dependency>
                  <dependency><groupId>${other.group}</groupId><artifactId>x</artifactId></dependency>
                </dependencies></project>""");
        assertEquals(List.of("org.me:core", "org.me:util"), names(own));
        assertEquals(List.of("${other.group}:x"), own.unread().stream().map(u -> u.dependency().name()).toList());

        Dependencies.Parsed inherited = JavaBuildFiles.pom("""
                <project><parent><groupId>org.parent</groupId><artifactId>p</artifactId><version>1</version></parent>
                  <dependencies>
                    <dependency><groupId>${project.groupId}</groupId><artifactId>core</artifactId></dependency>
                  </dependencies></project>""");
        assertEquals(List.of("org.parent:core"), names(inherited));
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

    // ---------- Gradle ----------

    static final String NOT_READ = "not a Maven dependency this tool can read";

    static List<String> unread(Dependencies.Parsed p) {
        return p.unread().stream().map(u -> u.dependency().name() + " -> " + u.reason()).toList();
    }

    @Test
    void gradleKotlinAndGroovyForms() {
        Dependencies.Parsed p = JavaBuildFiles.gradle("""
                dependencies {
                    implementation("org.a:x:1")
                    api 'org.b:y:2'
                    testImplementation("org.c:z")
                    implementation(platform("org.d:bom:3"))
                    runtimeOnly group: 'org.e', name: 'w', version: '4'
                    implementation("org.f:v:5:linux@jar")
                    implementation(
                        "org.g:multi:1"
                    )
                    implementation("org.h:conf:1") {
                        exclude(group = "org.x", module = "y")
                    }
                    constraints {
                        implementation("org.ignored:constraint:1")
                    }
                }""", Map.of());
        assertEquals("maven", p.ecosystem());
        assertEquals(List.of("org.a:x", "org.b:y", "org.c:z(dev)", "org.d:bom", "org.e:w", "org.f:v", "org.g:multi",
                "org.h:conf"), names(p));
        assertEquals(List.of(), unread(p));
    }

    @Test
    void gradleCatalogReferences() {
        Dependencies.Parsed p = JavaBuildFiles.gradle("""
                dependencies {
                    testImplementation(libs.junit.jupiter)
                    implementation libs.missing
                }""", Map.of("junit.jupiter", "org.junit.jupiter:junit-jupiter"));
        assertEquals(List.of("org.junit.jupiter:junit-jupiter(dev)"), names(p));
        assertEquals(List.of("implementation libs.missing -> " + NOT_READ), unread(p));
    }

    @Test
    void gradleVariablesAndUnknownLines() {
        Dependencies.Parsed p = JavaBuildFiles.gradle("""
                dependencies {
                    implementation("org.a:$name:1")
                    implementation(project(":core"))
                    implementation(kotlin("stdlib"))
                    implementation(files("x.jar"))
                }""", Map.of());
        assertEquals(List.of(), names(p));
        assertEquals(List.of("org.a:$name:1 -> name set by a variable",
                "implementation(project(\":core\")) -> " + NOT_READ,
                "implementation(kotlin(\"stdlib\")) -> " + NOT_READ,
                "implementation(files(\"x.jar\")) -> " + NOT_READ), unread(p));
    }

    @Test
    void gradleVariableVersionStillReadsTheName() {
        Dependencies.Parsed p = JavaBuildFiles.gradle("""
                dependencies {
                    implementation("com.squareup.okhttp3:okhttp:$okhttpVersion")
                    implementation("org.a:x:${libs.versions.x.get()}")
                }""", Map.of());
        assertEquals(List.of("com.squareup.okhttp3:okhttp", "org.a:x"), names(p));
        assertEquals(List.of(), unread(p));
    }

    @Test
    void gradleBuildscriptClasspathIsNotAProjectDependency() {
        Dependencies.Parsed p = JavaBuildFiles.gradle("""
                buildscript {
                    dependencies { classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:1.9.0") }
                }
                dependencies { implementation("org.a:x:1") }""", Map.of());
        assertEquals(List.of("org.a:x"), names(p));
        assertEquals(List.of("classpath(\"org.jetbrains.kotlin:kotlin-gradle-plugin:1.9.0\") -> build plugin, not checked"),
                unread(p));
    }

    @Test
    void gradleKotlinMultiplatformSourceSets() {
        Dependencies.Parsed p = JavaBuildFiles.gradle("""
                kotlin {
                    sourceSets {
                        commonMain.dependencies { implementation("io.ktor:ktor-client-core:2.3.0") }
                        commonTest.dependencies { implementation(kotlin("test")) }
                    }
                }""", Map.of());
        assertEquals(List.of("io.ktor:ktor-client-core"), names(p));
        assertEquals(1, p.unread().size());
    }

    @Test
    void gradleMapFormAcrossLines() {
        Dependencies.Parsed p = JavaBuildFiles.gradle("""
                dependencies {
                    implementation group: 'org.a',
                            name: 'x',
                            version: '1'
                }""", Map.of());
        assertEquals(List.of("org.a:x"), names(p));
        assertEquals(List.of(), unread(p));
    }

    @Test
    void gradleAndroidTestIsDev() {
        Dependencies.Parsed p = JavaBuildFiles.gradle("""
                dependencies {
                    androidTestImplementation("org.a:x:1")
                    kapt("org.b:y:1")
                }""", Map.of());
        assertEquals(List.of("org.a:x(dev)", "org.b:y"), names(p));
    }

    @Test
    void gradleOnlyInsideDependenciesBlocks() {
        Dependencies.Parsed p = JavaBuildFiles.gradle("""
                plugins { id("org.no:plugin:1") }
                repositories { maven("https://example.com/a:b") }
                // implementation("org.no:comment:1")
                /* dependencies { implementation("org.no:block:1") } */
                val myDependencies = listOf("org.no:list:1")
                dependencies {
                    implementation("org.a:x:1")
                    // implementation("org.no:line:1")
                    /* implementation("org.no:inline:1") */
                }
                subprojects {
                    dependencies { implementation("org.b:y:2") }
                }""", Map.of());
        assertEquals(List.of("org.a:x", "org.b:y"), names(p));
        assertEquals(List.of(), unread(p));
    }

    @Test
    void gradleBracesInStringsAndComments() {
        Dependencies.Parsed p = JavaBuildFiles.gradle("""
                dependencies {
                    implementation("org.a:x:1") // }
                    implementation("org.b:y:2") /* { */
                    implementation('org.c:z:3') // "
                }""", Map.of());
        assertEquals(List.of("org.a:x", "org.b:y", "org.c:z"), names(p));
    }

    @Test
    void catalogForms() {
        String toml = """
                [versions]
                j = "2.17.0"
                [libraries]
                a = "org.a:x:1"
                jackson_core = { module = "com.f:jackson-core", version.ref = "j" }
                junit-jupiter = { group = "org.junit.jupiter", name = "junit-jupiter" }
                # comment = "org.no:no:1"
                [plugins]
                p = { id = "org.p", version = "1" }
                """;
        assertEquals(Map.of("a", "org.a:x", "jackson.core", "com.f:jackson-core",
                "junit.jupiter", "org.junit.jupiter:junit-jupiter"), JavaBuildFiles.catalog(toml));
        assertEquals(List.of("org.a:x", "com.f:jackson-core", "org.junit.jupiter:junit-jupiter"),
                names(JavaBuildFiles.catalogFile(toml)));
    }

    @Test
    void readsThisProjectsBuildFile() throws Exception {
        Dependencies.Parsed p = JavaBuildFiles.gradle(
                Files.readString(Path.of("test/repomonitor/fixtures/build.gradle.kts")), Map.of());
        assertEquals(List.of("com.anthropic:anthropic-java", "org.junit:junit-bom(dev)",
                "org.junit.jupiter:junit-jupiter(dev)", "org.junit.platform:junit-platform-launcher(dev)"), names(p));
        assertEquals(List.of(), unread(p));
    }

    @Test
    void pomThatIsNotXml() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> JavaBuildFiles.pom("{ nope"));
        assertTrue(e.getMessage().startsWith("Not a valid pom.xml"), e.getMessage());
    }
}
