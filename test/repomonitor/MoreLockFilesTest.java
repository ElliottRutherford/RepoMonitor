package repomonitor;

import org.junit.jupiter.api.Test;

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
}
