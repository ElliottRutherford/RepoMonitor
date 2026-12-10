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
