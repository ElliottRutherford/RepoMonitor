package repomonitor;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import repomonitor.Dependencies.Dependency;
import repomonitor.Dependencies.Parsed;
import repomonitor.Dependencies.Unmapped;

/** Reads a Python project's dependencies from requirements*.txt and pyproject.toml, as text only. */
final class PythonFiles {

    private PythonFiles() {}

    static final String INCLUDED = "included file, not read (load it on its own)";
    static final String NOT_READ = "not a Python requirement this tool can read";

    private static final Pattern INCLUDE = Pattern.compile("^(-r|--requirement|-c|--constraint)(\\s|=|$).*");
    private static final Pattern EDITABLE = Pattern.compile("^(-e|--editable)[\\s=]+(.*)$");
    private static final Pattern NAME_AT_URL = Pattern.compile("^([A-Za-z0-9][\\w.-]*)\\s*(?:\\[[^\\]]*\\])?\\s*@\\s*(\\S+?)\\s*(?:;.*)?$");
    private static final Pattern REQUIREMENT = Pattern.compile(
            "^([A-Za-z0-9](?:[A-Za-z0-9._-]*[A-Za-z0-9])?)\\s*(?:\\[[^\\]]*\\])?\\s*([^;]*)(?:;.*)?$");
    private static final Pattern EGG = Pattern.compile("#egg=([\\w.-]+)");

    /** PyPI's name form: lower case, each run of "-", "_" and "." as one "-". */
    static String normalize(String name) {
        return name.toLowerCase(Locale.ROOT).replaceAll("[-_.]+", "-");
    }

    /** A requirements file. dev: every entry is test-only (requirements-dev.txt and the like). */
    static Parsed requirements(String text, boolean dev) {
        List<Dependency> deps = new ArrayList<>();
        List<Unmapped> unread = new ArrayList<>();
        for (String raw : text.replaceAll("\\\\\\R", " ").split("\\R")) {
            String line = raw.replaceFirst("(^|\\s)#.*$", "").strip();
            if (line.isEmpty()) continue;
            if (INCLUDE.matcher(line).matches()) {
                unread.add(new Unmapped(new Dependency(line, "", dev), INCLUDED));
                continue;
            }
            Matcher editable = EDITABLE.matcher(line);
            if (editable.matches()) line = editable.group(2).strip();
            else if (line.startsWith("-")) continue;   // -i, --find-links and other settings, not dependencies
            pep508(line.replaceFirst("\\s+--\\S.*$", ""), dev, deps, unread);
        }
        return new Parsed("pypi", deps, unread);
    }

    /** One dependency in PEP 508 form ("requests[socks]>=2; python_version<'3.12'", "pkg @ url"), a URL or a path. */
    static void pep508(String entry, boolean dev, List<Dependency> deps, List<Unmapped> unread) {
        String e = entry.strip();
        Matcher at = NAME_AT_URL.matcher(e);
        if (at.matches()) {
            url(at.group(1), at.group(2), dev, deps, unread);
        } else if (isPath(e)) {
            unread.add(new Unmapped(new Dependency(e, "", dev), NpmRegistry.NON_REGISTRY));
        } else if (e.contains("://") || e.startsWith("git+")) {
            String u = e.split("[\\s;]", 2)[0];
            Matcher egg = EGG.matcher(u);
            url(egg.find() ? egg.group(1) : lastSegment(u), u, dev, deps, unread);
        } else {
            Matcher r = REQUIREMENT.matcher(e);
            if (r.matches()) deps.add(new Dependency(r.group(1), r.group(2).strip(), dev));
            else unread.add(new Unmapped(new Dependency(e, "", dev), NOT_READ));
        }
    }

    // ---------- pyproject.toml ----------

    private static final java.util.Set<String> DEV_GROUPS =
            java.util.Set.of("dev", "test", "tests", "testing", "lint", "docs", "doc", "typing");
    private static final Pattern ENTRY = Pattern.compile("^(\"[^\"]+\"|'[^']+'|[\\w.-]+)\\s*=\\s*(.*)$");
    private static final Pattern TOML_STRING = Pattern.compile("\"((?:[^\"\\\\]|\\\\.)*)\"|'([^']*)'");
    private static final Pattern POETRY_GROUP = Pattern.compile("^tool\\.poetry\\.group\\.([^.]+)\\.dependencies$");

    /**
     * [project] dependencies and optional-dependencies, [dependency-groups], and Poetry's dependency tables.
     * shortcut: a line scanner for the TOML these tables use, not a full TOML reader; upgrade if real files break it.
     */
    static Parsed pyproject(String text) {
        return scan(text, false);
    }

    /** A Pipfile: [packages] and [dev-packages]. */
    static Parsed pipfile(String text) {
        return scan(text, true);
    }

    private static Parsed scan(String text, boolean pipfile) {
        List<Dependency> deps = new ArrayList<>();
        List<Unmapped> unread = new ArrayList<>();
        String section = "";
        String[] lines = text.split("\\R");
        for (int i = 0; i < lines.length; i++) {
            String line = withoutComment(lines[i]).strip();
            if (line.startsWith("[")) {   // [[array-of-tables]] such as [[tool.poetry.source]] end a section too
                section = line.replaceAll("[\\[\\]\\s\"]", "");
                continue;
            }
            Matcher m = ENTRY.matcher(line);
            if (!m.matches()) continue;
            StringBuilder value = new StringBuilder(m.group(2));
            while (unbalanced(value) && i + 1 < lines.length) value.append(' ').append(withoutComment(lines[++i]));
            entry(pipfile, section, m.group(1).replaceAll("^[\"']|[\"']$", ""), value.toString().strip(), deps, unread);
        }
        return new Parsed("pypi", deps, unread);
    }

    private static void entry(boolean pipfile, String section, String key, String value,
                              List<Dependency> deps, List<Unmapped> unread) {
        if (pipfile) {
            if (section.equals("packages")) nameTable(key, value, false, deps, unread);
            else if (section.equals("dev-packages")) nameTable(key, value, true, deps, unread);
        } else if (section.equals("project") && key.equals("dependencies")) {
            for (String s : strings(value)) pep508(s, false, deps, unread);
        } else if (section.equals("project.optional-dependencies")) {
            for (String s : strings(value)) pep508(s, DEV_GROUPS.contains(key.toLowerCase(Locale.ROOT)), deps, unread);
        } else if (section.equals("dependency-groups")) {
            for (String s : strings(value.replaceAll("\\{[^}]*\\}", ""))) pep508(s, true, deps, unread);   // skip {include-group}
        } else {
            Matcher group = POETRY_GROUP.matcher(section);
            boolean dev;
            if (section.equals("tool.poetry.dependencies")) dev = false;
            else if (section.equals("tool.poetry.dev-dependencies")) dev = true;
            else if (group.matches()) dev = !group.group(1).equals("main");
            else return;
            if (!key.equalsIgnoreCase("python")) nameTable(key, value, dev, deps, unread);
        }
    }

    /** One `name = "version"` or `name = { version = …, git = …, path = … }` entry (Poetry, Pipfile). */
    private static void nameTable(String key, String value, boolean dev, List<Dependency> deps, List<Unmapped> unread) {
        if (!value.startsWith("{")) {
            List<String> s = strings(value);
            deps.add(new Dependency(key, s.isEmpty() ? "" : s.get(0), dev));
        } else if (!inline(value, "git").isEmpty()) {
            url(key, inline(value, "git"), dev, deps, unread);
        } else if (!inline(value, "path").isEmpty() || !inline(value, "url").isEmpty()
                || !inline(value, "file").isEmpty()) {
            unread.add(new Unmapped(new Dependency(key, "", dev), NpmRegistry.NON_REGISTRY));
        } else {
            deps.add(new Dependency(key, inline(value, "version"), dev));
        }
    }

    /** The string values in a TOML value, in order. */
    private static List<String> strings(String value) {
        List<String> out = new ArrayList<>();
        Matcher m = TOML_STRING.matcher(value);
        while (m.find()) out.add(m.group(1) != null ? m.group(1).replace("\\\"", "\"") : m.group(2));
        return out;
    }

    /** key's string value in an inline table such as { git = "…", tag = "v1" }, or "". */
    private static String inline(String table, String key) {
        Matcher m = Pattern.compile("(?:^|[{,\\s])" + key + "\\s*=\\s*(\"[^\"]*\"|'[^']*')").matcher(table);
        return m.find() ? m.group(1).substring(1, m.group(1).length() - 1) : "";
    }

    private static boolean unbalanced(CharSequence value) {
        int depth = 0;
        char quote = 0;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (quote != 0) {
                if (c == '\\' && quote == '"') i++;
                else if (c == quote) quote = 0;
            } else if (c == '"' || c == '\'') quote = c;
            else if (c == '[' || c == '{') depth++;
            else if (c == ']' || c == '}') depth--;
        }
        return depth > 0;
    }

    private static String withoutComment(String line) {
        char quote = 0;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (quote != 0) {
                if (c == '\\' && quote == '"') i++;
                else if (c == quote) quote = 0;
            } else if (c == '"' || c == '\'') quote = c;
            else if (c == '#') return line.substring(0, i);
        }
        return line;
    }

    private static void url(String name, String url, boolean dev, List<Dependency> deps, List<Unmapped> unread) {
        if (gitHubRepo(url) != null) deps.add(new Dependency(name, url, dev));
        else unread.add(new Unmapped(new Dependency(name, url, dev), NpmRegistry.NON_REGISTRY));
    }

    /** "owner/name" for a GitHub URL such as git+https://github.com/o/r.git@v1#egg=x, else null. */
    static String gitHubRepo(String url) {
        String u = url.replaceFirst("^git\\+", "").replaceFirst("[#?].*$", "").replaceFirst("@[^/@]*$", "");
        return NpmRegistry.repoFromUrl(u);
    }

    private static boolean isPath(String e) {
        return e.equals(".") || e.startsWith("./") || e.startsWith("../") || e.startsWith("/")
                || e.startsWith("file:") || e.matches("^[A-Za-z]:[\\\\/].*") || e.startsWith(".\\");
    }

    private static String lastSegment(String url) {
        String path = url.replaceFirst("[#?].*$", "").replaceFirst("/+$", "");
        String last = path.substring(path.lastIndexOf('/') + 1).replaceFirst("@.*$", "");
        return last.endsWith(".git") ? last.substring(0, last.length() - 4) : last;
    }
}
