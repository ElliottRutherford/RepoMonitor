package repomonitor;

import java.util.regex.Pattern;

/** Known vulnerabilities from OSV.dev, for exactly pinned versions and for each package's newest release. */
final class Vulnerabilities {

    /** A plain version: 1.2.3, with an optional -pre and +build part. */
    private static final Pattern VERSION = Pattern.compile("\\d+(\\.\\d+)*(-[0-9A-Za-z.-]+)?(\\+[0-9A-Za-z.-]+)?");

    /** The version a build file pins exactly, or null for a range, a variable or nothing. */
    static String pinned(String ecosystem, String spec) {
        String s = spec == null ? "" : spec.strip();
        if (s.isEmpty()) return null;
        String v = switch (ecosystem) {
            case "go" -> s;   // go.mod versions are always exact
            case "maven", "nuget" -> s.matches(".*[\\[\\](),$+*].*") ? null : s;
            case "pypi" -> s.startsWith("==") && !s.startsWith("===") ? s.substring(2).strip() : null;
            case "cargo" -> s.startsWith("=") ? s.substring(1).strip() : null;
            case "rubygems" -> s.startsWith("=") ? s.substring(1).strip() : s;
            default -> s;   // npm, Composer, pub: a bare version (Composer may write v1.2.3)
        };
        if (v == null) return null;
        String plain = ecosystem.equals("go") || ecosystem.equals("packagist") ? v.replaceFirst("^v(?=\\d)", "") : v;
        return VERSION.matcher(plain).matches() ? v : null;
    }
}
