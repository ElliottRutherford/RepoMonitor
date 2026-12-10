package repomonitor;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;

import repomonitor.Dependencies.Dependency;
import repomonitor.Dependencies.Parsed;
import repomonitor.Dependencies.Unmapped;

/** Reads the crates a Cargo.toml depends on. */
final class CargoFiles {

    private static final Set<String> SECTIONS = Set.of("dependencies", "dev-dependencies", "build-dependencies");

    private CargoFiles() {}

    /**
     * [dependencies], [dev-dependencies], [build-dependencies], their [target.<cfg>.…] and [workspace.…] forms, and the
     * [dependencies.<name>] table form. Dev and build dependencies are marked dev.
     * shortcut: the same TOML line scanner as pyproject.toml, not a full TOML reader; upgrade if real files break it.
     */
    static Parsed parse(String text) {
        List<Dependency> deps = new ArrayList<>();
        List<Unmapped> unread = new ArrayList<>();
        String section = null;   // the dependency section we are in, or null
        String table = null;     // crate name of a [dependencies.<name>] table
        StringBuilder tableBody = new StringBuilder();
        String[] lines = text.split("\\R");
        for (int i = 0; i < lines.length; i++) {
            String line = PythonFiles.withoutComment(lines[i]).strip();
            if (line.startsWith("[")) {
                if (table != null) entry(table, "{" + tableBody + "}", dev(section), deps, unread);
                table = null;
                tableBody.setLength(0);
                section = null;
                if (line.startsWith("[[")) continue;   // [[bin]] and friends
                List<String> path = segments(line.substring(1, line.lastIndexOf(']') < 1 ? line.length() : line.lastIndexOf(']')));
                int n = path.size();
                if (n >= 1 && SECTIONS.contains(path.get(n - 1))) {
                    section = path.get(n - 1);
                } else if (n >= 2 && SECTIONS.contains(path.get(n - 2))) {
                    section = path.get(n - 2);
                    table = path.get(n - 1);
                }
                continue;
            }
            if (section == null) continue;
            Matcher m = PythonFiles.ENTRY.matcher(line);
            if (!m.matches()) continue;
            StringBuilder value = new StringBuilder(m.group(2));
            while (PythonFiles.unbalanced(value) && i + 1 < lines.length) {
                value.append(' ').append(PythonFiles.withoutComment(lines[++i]));
            }
            String key = m.group(1).replaceAll("^[\"']|[\"']$", "");
            if (table != null) tableBody.append(tableBody.isEmpty() ? " " : ", ").append(key).append(" = ").append(value.toString().strip());
            else entry(key, value.toString().strip(), dev(section), deps, unread);
        }
        if (table != null) entry(table, "{" + tableBody + "}", dev(section), deps, unread);
        return new Parsed("cargo", deps, unread);
    }

    private static boolean dev(String section) {
        return !section.equals("dependencies");
    }

    /** The dotted parts of a table header, quotes removed; dots inside quotes don't split. */
    private static List<String> segments(String header) {
        List<String> out = new ArrayList<>();
        StringBuilder part = new StringBuilder();
        char quote = 0;
        for (char c : header.toCharArray()) {
            if (quote != 0) {
                if (c == quote) quote = 0;
                else part.append(c);
            } else if (c == '"' || c == '\'') {
                quote = c;
            } else if (c == '.') {
                out.add(part.toString().strip());
                part.setLength(0);
            } else {
                part.append(c);
            }
        }
        out.add(part.toString().strip());
        return out;
    }

    /** One `name = "1.0"` or `name = { version = …, package = …, git = …, path = …, registry = … }` entry. */
    private static void entry(String key, String value, boolean dev, List<Dependency> deps, List<Unmapped> unread) {
        if (!value.startsWith("{")) {
            List<String> s = PythonFiles.strings(value);
            deps.add(new Dependency(key, s.isEmpty() ? "" : s.get(0), dev));
            return;
        }
        String renamed = PythonFiles.inline(value, "package");
        String name = renamed.isEmpty() ? key : renamed;
        String git = PythonFiles.inline(value, "git");
        String registry = PythonFiles.inline(value, "registry");
        if (!git.isEmpty()) {
            if (PythonFiles.gitHubRepo(git) != null) deps.add(new Dependency(name, git, dev));
            else unread.add(new Unmapped(new Dependency(name, "", dev), NpmRegistry.NON_REGISTRY));
        } else if (!PythonFiles.inline(value, "path").isEmpty()) {
            unread.add(new Unmapped(new Dependency(name, "", dev), NpmRegistry.NON_REGISTRY));
        } else if (!registry.isEmpty()) {
            unread.add(new Unmapped(new Dependency(name, "", dev), "not on crates.io (registry " + registry + ")"));
        } else {
            deps.add(new Dependency(name, PythonFiles.inline(value, "version"), dev));
        }
    }
}
