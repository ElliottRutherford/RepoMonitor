package repomonitor;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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
        // the section's entries in file order: crate -> its value; dotted keys (serde.version = "1") and the table
        // form build an inline table "{ version = "1", … }"
        Map<String, StringBuilder> entries = new LinkedHashMap<>();
        Set<String> built = new HashSet<>();
        String[] lines = text.split("\\R");
        for (int i = 0; i < lines.length; i++) {
            String line = PythonFiles.withoutComment(lines[i]).strip();
            if (line.startsWith("[")) {
                flush(entries, built, section, deps, unread);
                table = null;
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
            String rawKey = m.group(1);
            String key = rawKey.replaceAll("^[\"']|[\"']$", "");
            int dot = rawKey.startsWith("\"") || rawKey.startsWith("'") ? -1 : key.indexOf('.');
            String crate = table != null ? table : dot > 0 ? key.substring(0, dot) : key;
            String sub = table != null ? key : dot > 0 ? key.substring(dot + 1) : null;
            if (sub == null) {
                entries.put(crate, new StringBuilder(value.toString().strip()));
            } else {
                StringBuilder body = entries.computeIfAbsent(crate, k -> new StringBuilder());
                built.add(crate);
                body.append(body.isEmpty() ? "" : ", ").append(sub).append(" = ").append(value.toString().strip());
            }
        }
        flush(entries, built, section, deps, unread);
        return new Parsed("cargo", deps, unread);
    }

    private static void flush(Map<String, StringBuilder> entries, Set<String> built, String section,
                              List<Dependency> deps, List<Unmapped> unread) {
        for (Map.Entry<String, StringBuilder> e : entries.entrySet()) {
            String value = built.contains(e.getKey()) ? "{ " + e.getValue() + " }" : e.getValue().toString();
            entry(e.getKey(), value, dev(section), deps, unread);
        }
        entries.clear();
        built.clear();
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
        if (registry.isEmpty()) registry = PythonFiles.inline(value, "registry-index");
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
