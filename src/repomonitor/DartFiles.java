package repomonitor;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import repomonitor.Dependencies.Dependency;
import repomonitor.Dependencies.Parsed;
import repomonitor.Dependencies.Unmapped;

/**
 * Reads the packages a pubspec.yaml lists under dependencies and dev_dependencies. A line reader for the forms
 * pubspec files use (plain versions, nested blocks, inline {...} maps), not a full YAML parser.
 */
final class DartFiles {

    /** key: value, where the key holds no colon (a URL value may). */
    static final String UNREADABLE = "not a pubspec entry this tool can read";

    private static final Pattern SECTION = Pattern.compile("(dev_)?dependencies\\s*:\\s*(.*)");
    private static final Pattern KEY = Pattern.compile("^(\"[^\"]*\"|'[^']*'|[^:\\s\"'][^:]*?)\\s*:(?:\\s+(.*))?$");

    private DartFiles() {}

    private record Line(int indent, String text) {}

    static Parsed parse(String text) {
        List<Dependency> deps = new ArrayList<>();
        List<Unmapped> unread = new ArrayList<>();
        List<Line> lines = new ArrayList<>();
        for (String raw : text.split("\\r?\\n")) {
            String t = withoutComment(raw.replace("\t", "    ")).stripTrailing();
            if (!t.isBlank()) lines.add(new Line(t.length() - t.stripLeading().length(), t.strip()));
        }
        for (int i = 0; i < lines.size(); i++) {
            Line top = lines.get(i);
            if (top.indent() != 0) continue;
            Matcher section = SECTION.matcher(top.text());
            if (!section.matches()) continue;
            boolean dev = section.group(1) != null;
            int end = i + 1;
            while (end < lines.size() && lines.get(end).indent() > 0) end++;
            String inline = section.group(2).strip();
            if (inline.startsWith("{")) {   // dependencies: { http: ^1.0.0 }, possibly over several lines
                for (Map.Entry<String, Object> e : flow(joined(inline, lines.subList(i + 1, end))).entrySet()) {
                    add(e.getKey(), e.getValue(), dev, deps, unread);
                }
                i = end - 1;
                continue;
            }
            List<Line> body = lines.subList(i + 1, end);
            int at = 0;
            while (at < body.size()) {   // each entry: a line at the section's first indent, then its deeper lines
                Line entry = body.get(at);
                int next = at + 1;
                while (next < body.size() && body.get(next).indent() > entry.indent()) next++;
                Matcher m = KEY.matcher(entry.text());
                if (entry.text().startsWith("-")) {   // a list where pubspec wants name: version; pub rejects it too
                    String name = unquote(entry.text().substring(1).split(":", 2)[0]);
                    unread.add(new Unmapped(new Dependency(name, "", dev), UNREADABLE));
                } else if (m.matches()) {
                    String value = m.group(2) == null ? "" : m.group(2).strip();
                    Object v = value.isEmpty() && next > at + 1 ? block(body.subList(at + 1, next))
                            : value.startsWith("{") ? flow(joined(value, body.subList(at + 1, next))) : unquote(value);
                    add(unquote(m.group(1)), v, dev, deps, unread);
                }
                at = next;
            }
            i = end - 1;
        }
        return new Parsed("pub", deps, unread);
    }

    private static void add(String name, Object value, boolean dev, List<Dependency> deps, List<Unmapped> unread) {
        if (!(value instanceof Map<?, ?> m)) {
            deps.add(new Dependency(name, (String) value, dev));
            return;
        }
        if (m.containsKey("sdk")) return;   // flutter, flutter_test...: part of the SDK, not packages
        String version = m.get("version") instanceof String s ? s : "";
        if (m.containsKey("git")) {
            String url = urlOf(m.get("git"));
            if (PythonFiles.gitHubRepo(url) != null) deps.add(new Dependency(name, url, dev));
            else unread.add(new Unmapped(new Dependency(name, version, dev), NpmRegistry.NON_REGISTRY));
        } else if (m.containsKey("path")) {
            unread.add(new Unmapped(new Dependency(name, version, dev), NpmRegistry.NON_REGISTRY));
        } else if (m.containsKey("hosted")) {
            String url = urlOf(m.get("hosted"));   // hosted: <name> or {name: ...} without a url means the default server
            String host = url.contains("://") ? NpmRegistry.hostOf(url) : "pub.dev";
            if (host.equalsIgnoreCase("pub.dev") || host.equalsIgnoreCase("pub.dartlang.org")) {
                deps.add(new Dependency(name, version, dev));
            } else {
                unread.add(new Unmapped(new Dependency(name, version, dev), "not on pub.dev (hosted at " + host + ")"));
            }
        } else {
            deps.add(new Dependency(name, version, dev));
        }
    }

    /** An inline map's text, with its following deeper lines when it runs over several lines. */
    private static String joined(String first, List<Line> rest) {
        if (first.chars().filter(c -> c == '{').count() == first.chars().filter(c -> c == '}').count()) return first;
        StringBuilder text = new StringBuilder(first);
        for (Line l : rest) text.append(' ').append(l.text());
        return text.toString();
    }

    private static String urlOf(Object v) {
        return v instanceof Map<?, ?> m ? (m.get("url") instanceof String s ? s : "") : String.valueOf(v);
    }

    /** An entry's nested lines: key: value pairs, one more level for keys with blocks of their own (git:, hosted:). */
    private static Map<String, Object> block(List<Line> lines) {
        Map<String, Object> map = new LinkedHashMap<>();
        int at = 0;
        while (at < lines.size()) {
            Line l = lines.get(at);
            int next = at + 1;
            while (next < lines.size() && lines.get(next).indent() > l.indent()) next++;
            Matcher m = KEY.matcher(l.text());
            if (m.matches()) {
                String value = m.group(2) == null ? "" : m.group(2).strip();
                map.put(unquote(m.group(1)), value.isEmpty() && next > at + 1 ? block(lines.subList(at + 1, next))
                        : value.startsWith("{") ? flow(joined(value, lines.subList(at + 1, next))) : unquote(value));
            }
            at = next;
        }
        return map;
    }

    /** An inline map: {git: https://..., version: ^1.0.0}, nested maps allowed. */
    private static Map<String, Object> flow(String text) {
        Map<String, Object> map = new LinkedHashMap<>();
        String inner = text.strip();
        inner = inner.substring(1, inner.endsWith("}") ? inner.length() - 1 : inner.length());
        int depth = 0;
        int start = 0;
        for (int i = 0; i <= inner.length(); i++) {
            char c = i < inner.length() ? inner.charAt(i) : ',';
            if (c == '{') depth++;
            else if (c == '}') depth--;
            else if (c == ',' && depth == 0) {
                Matcher m = KEY.matcher(inner.substring(start, i).strip());
                if (m.matches()) {
                    String value = m.group(2) == null ? "" : m.group(2).strip();
                    map.put(unquote(m.group(1)), value.startsWith("{") ? flow(value) : unquote(value));
                }
                start = i + 1;
            }
        }
        return map;
    }

    private static String unquote(String s) {
        String t = s.strip();
        if (t.length() >= 2 && (t.startsWith("\"") && t.endsWith("\"") || t.startsWith("'") && t.endsWith("'"))) {
            return t.substring(1, t.length() - 1);
        }
        return t.equals("null") || t.equals("~") ? "" : t;   // YAML's null: no version given
    }

    /** YAML comments start with # at the line start or after a space, outside quotes (so URL fragments stay). */
    private static String withoutComment(String line) {
        char quote = 0;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (quote != 0) {
                if (c == quote) quote = 0;
            } else if (c == '"' || c == '\'') {
                quote = c;
            } else if (c == '#' && (i == 0 || Character.isWhitespace(line.charAt(i - 1)))) {
                return line.substring(0, i);
            }
        }
        return line;
    }
}
