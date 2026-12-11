package repomonitor;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class VulnerabilitiesTest {

    private static void pinned(String ecosystem, String spec, String expected) {
        assertEquals(expected, Vulnerabilities.pinned(ecosystem, spec), ecosystem + " " + spec);
    }

    @Test
    void pinnedRules() {
        pinned("maven", "2.14.1", "2.14.1");
        pinned("maven", "[1.0,2.0)", null);
        pinned("maven", "${log4j.version}", null);
        pinned("maven", "1.+", null);
        pinned("nuget", "13.0.3", "13.0.3");
        pinned("nuget", "[1.0,)", null);
        pinned("go", "v1.2.3", "v1.2.3");
        pinned("pypi", "==2.31.0", "2.31.0");
        pinned("pypi", "== 2.31.0", "2.31.0");
        pinned("pypi", "===1", null);
        pinned("pypi", "==1.*", null);
        pinned("pypi", ">=1", null);
        pinned("npm", "4.17.15", "4.17.15");
        pinned("npm", "^4.17.15", null);
        pinned("npm", "v1.0.0", null);
        pinned("npm", "1.0.0-beta.1", "1.0.0-beta.1");
        pinned("packagist", "v1.2.3", "v1.2.3");
        pinned("packagist", "1.2.3", "1.2.3");
        pinned("packagist", "^1.2", null);
        pinned("pub", "1.2.0", "1.2.0");
        pinned("pub", "^1.2.0", null);
        pinned("cargo", "=1.0.0", "1.0.0");
        pinned("cargo", "1.0.0", null);
        pinned("rubygems", "= 7.1.0", "7.1.0");
        pinned("rubygems", "7.1.0", "7.1.0");
        pinned("rubygems", "~> 7.1", null);
        for (String eco : new String[] {"maven", "nuget", "go", "pypi", "npm", "packagist", "pub", "cargo", "rubygems"}) {
            pinned(eco, "", null);
        }
    }
}
