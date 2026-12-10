package repomonitor;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Reads a package.json and finds the GitHub repository behind each npm dependency. */
final class NpmRegistry {

    /** One direct dependency. spec is the version as written, e.g. "^4.18.0" or "github:o/r". */
    record Dependency(String name, String spec, boolean dev) {}

    /**
     * The packages in "dependencies" and then "devDependencies", in file order. A package listed in
     * both counts once, as a normal dependency. Throws IllegalArgumentException if the text is not a
     * JSON object.
     */
    static List<Dependency> parse(String packageJsonText) {
        String text = packageJsonText.startsWith("﻿") ? packageJsonText.substring(1) : packageJsonText;
        Object root;
        try {
            root = Json.parse(text);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("Not a valid package.json: " + e.getMessage());
        }
        if (!(root instanceof Map<?, ?>)) {
            throw new IllegalArgumentException("Not a valid package.json: it should be a JSON object");
        }
        Map<String, Dependency> byName = new LinkedHashMap<>();
        for (String section : List.of("dependencies", "devDependencies")) {
            if (!(Json.at(root, section) instanceof Map<?, ?> deps)) continue;
            boolean dev = section.equals("devDependencies");
            for (Map.Entry<?, ?> e : deps.entrySet()) {
                String name = String.valueOf(e.getKey());
                byName.putIfAbsent(name, new Dependency(name, String.valueOf(e.getValue()), dev));
            }
        }
        return new ArrayList<>(byName.values());
    }

    private static final Pattern WITH_SCHEME = Pattern.compile("^[a-z][a-z0-9+.-]*://(?:[^/@]*@)?([^/:]+)(?::\\d+)?(.*)$");
    private static final Pattern SCP_LIKE = Pattern.compile("^[^/@:\\s]+@([^/:]+):(.*)$");

    /** {host, path} for URL and scp-style forms ("git@host:o/r"), or null. */
    private static String[] split(String repository) {
        String s = repository.strip();
        if (s.startsWith("git+")) s = s.substring(4);
        int hash = s.indexOf('#');
        if (hash >= 0) s = s.substring(0, hash);
        Matcher m = WITH_SCHEME.matcher(s);
        if (!m.matches()) m = SCP_LIKE.matcher(s);
        if (!m.matches()) return null;
        String host = m.group(1).toLowerCase(Locale.ROOT);
        if (host.startsWith("www.")) host = host.substring(4);
        return new String[] {host, m.group(2)};
    }

    /**
     * "owner/name" for a GitHub repository in any form npm uses (git+https://, git://, git@github.com:,
     * github:o/r, the o/r shorthand, links into a subfolder), or null if it is not on GitHub.
     */
    static String repoFromUrl(String repository) {
        String host;
        String path;
        String s = repository.strip();
        String[] parts = split(s);
        if (parts != null) {
            host = parts[0];
            path = parts[1];
        } else if (s.startsWith("github:")) {
            host = "github.com";
            path = s.substring("github:".length());
        } else if (!s.contains(":")) {
            host = "github.com";   // npm's "owner/repo" shorthand means GitHub
            path = s;
        } else {
            return null;
        }
        if (!host.equals("github.com")) return null;
        int hash = path.indexOf('#');
        if (hash >= 0) path = path.substring(0, hash);
        String[] segments = path.replaceFirst("^/+", "").split("/");
        if (segments.length < 2 || segments[0].isEmpty() || segments[1].isEmpty()) return null;
        String name = segments[1].endsWith(".git") ? segments[1].substring(0, segments[1].length() - 4) : segments[1];
        try {
            return GitHubClient.normalizeRepo(segments[0] + "/" + name);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /** The host of a repository URL, for "repository not on GitHub: <host>"; "unknown" if there is none. */
    static String hostOf(String repository) {
        String[] parts = split(repository);
        return parts == null ? "unknown" : parts[0];
    }
}
