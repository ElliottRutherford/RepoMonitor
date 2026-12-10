package repomonitor;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import repomonitor.Dependencies.Dependency;
import repomonitor.Dependencies.Parsed;
import repomonitor.Dependencies.Unmapped;

/** Reads the gems a Gemfile depends on, as text: the Gemfile is Ruby code and is never run. */
final class RubyFiles {

    static final String GEMSPEC = "gemspec: dependencies are in the .gemspec file, which is code";

    private static final Pattern GEM = Pattern.compile("^gem\\s*\\(?\\s*([\"'])([^\"']+)\\1(.*)$");
    private static final Pattern GROUP = Pattern.compile("^group\\b(.*?)\\bdo\\b.*$");
    private static final Pattern SOURCE_BLOCK = Pattern.compile("^source\\s*\\(?\\s*([\"'])([^\"']+)\\1.*\\bdo\\b.*$");
    private static final Pattern OPENS = Pattern.compile("^(if|unless|case|begin|while|until)\\b.*|.*\\bdo(\\s*\\|[^|]*\\|)?$");
    private static final Pattern OPTION = Pattern.compile("(?:\\b(\\w+):(?!:)|:(\\w+)\\s*=>)\\s*");
    private static final Pattern NAMES = Pattern.compile(":(\\w+)|\"([^\"]*)\"|'([^']*)'");
    private static final Set<String> SHIPPED = Set.of("default", "production");

    /** A block opened by "do" or "if": a group's dev flag and a source's URL, null where it sets neither. */
    private record Block(Boolean dev, String source) {}

    private RubyFiles() {}

    /**
     * gem lines, group blocks and options, github:/git:/path:/source:, source blocks and gemspec.
     * shortcut: a line scanner for the usual Gemfile shapes, not Ruby; lines it can't follow are skipped.
     */
    static Parsed parse(String text) {
        List<Dependency> deps = new ArrayList<>();
        List<Unmapped> unread = new ArrayList<>();
        Deque<Block> blocks = new ArrayDeque<>();
        for (String raw : text.split("\\R")) {
            String line = PythonFiles.withoutComment(raw).strip();
            if (line.equals("end") || line.startsWith("end ") || line.startsWith("end)")) {
                blocks.pollFirst();
                continue;
            }
            Matcher m = GEM.matcher(line);
            if (m.matches()) {
                gem(m.group(2), m.group(3), blocks, deps, unread);
            } else if (line.equals("gemspec") || line.startsWith("gemspec ") || line.startsWith("gemspec(")) {
                unread.add(new Unmapped(new Dependency("gemspec", "", false), GEMSPEC));
            } else if ((m = GROUP.matcher(line)).matches()) {
                blocks.push(new Block(dev(m.group(1)), null));
            } else if ((m = SOURCE_BLOCK.matcher(line)).matches()) {
                blocks.push(new Block(null, m.group(2)));
            } else if (OPENS.matcher(line).matches()) {
                blocks.push(new Block(null, null));
            }
        }
        return new Parsed("rubygems", deps, unread);
    }

    private static void gem(String name, String rest, Deque<Block> blocks, List<Dependency> deps, List<Unmapped> unread) {
        String masked = masked(rest);
        Matcher first = OPTION.matcher(masked);
        List<String> versions = PythonFiles.strings(first.find() ? rest.substring(0, first.start()) : rest);
        Map<String, String> options = new LinkedHashMap<>();   // key -> raw value text
        Matcher m = OPTION.matcher(masked);
        String key = null;
        int from = 0;
        while (m.find()) {
            if (key != null) options.put(key, rest.substring(from, m.start()).replaceAll("[,)\\s]+$", ""));
            key = m.group(1) != null ? m.group(1) : m.group(2);
            from = m.end();
        }
        if (key != null) options.put(key, rest.substring(from).replaceAll("[,)\\s]+$", ""));

        String groups = options.getOrDefault("groups", options.get("group"));
        boolean dev = groups != null ? dev(groups) : blocks.stream()
                .filter(b -> b.dev() != null).map(Block::dev).findFirst().orElse(false);
        String source = string(options.get("source"));
        if (source == null) source = blocks.stream().map(Block::source).filter(x -> x != null).findFirst().orElse(null);
        String github = string(options.get("github"));
        String git = string(options.get("git"));
        if (github != null) {
            deps.add(new Dependency(name, "https://github.com/" + github, dev));
        } else if (git != null) {
            if (PythonFiles.gitHubRepo(git) != null) deps.add(new Dependency(name, git, dev));
            else unread.add(new Unmapped(new Dependency(name, "", dev), NpmRegistry.NON_REGISTRY));
        } else if (options.containsKey("path")) {
            unread.add(new Unmapped(new Dependency(name, "", dev), NpmRegistry.NON_REGISTRY));
        } else if (source != null && !source.matches("https?://rubygems\\.org/?")) {
            unread.add(new Unmapped(new Dependency(name, "", dev), "not on rubygems.org (source " + source + ")"));
        } else {
            deps.add(new Dependency(name, versions.isEmpty() ? "" : versions.get(0), dev));
        }
    }

    /** text with every quoted string's inside replaced by x, so "https://…" can't look like an option. */
    private static String masked(String text) {
        StringBuilder sb = new StringBuilder(text);
        char quote = 0;
        for (int i = 0; i < sb.length(); i++) {
            char c = sb.charAt(i);
            if (quote != 0 && c == quote) quote = 0;
            else if (quote != 0) sb.setCharAt(i, 'x');
            else if (c == '"' || c == '\'') quote = c;
        }
        return sb.toString();
    }

    /** The first quoted string in an option's value, or null. */
    private static String string(String value) {
        if (value == null) return null;
        List<String> s = PythonFiles.strings(value);
        return s.isEmpty() ? null : s.get(0);
    }

    /** True unless every named group ships (default, production). */
    private static boolean dev(String groups) {
        Matcher m = NAMES.matcher(groups);
        while (m.find()) {
            String g = m.group(1) != null ? m.group(1) : m.group(2) != null ? m.group(2) : m.group(3);
            if (!SHIPPED.contains(g)) return true;
        }
        return false;
    }
}
