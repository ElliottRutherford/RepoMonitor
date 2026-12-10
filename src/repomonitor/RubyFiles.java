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
    private static final Pattern WHERE_BLOCK =   // source/git/github/path "…" do: where the gems inside come from
            Pattern.compile("^(source|git|github|path)\\s*\\(?\\s*([\"'])([^\"']+)\\2.*\\bdo\\b.*$");
    private static final Pattern ONE_LINE = Pattern.compile("^(.*?)\\b(gem\\b.*?)[;\\s]*\\bend\\)?$");
    private static final Pattern ENDS_BLOCK = Pattern.compile(".*\\bend\\)?$");
    private static final Pattern ENDS_DO = Pattern.compile(".*\\bdo(\\s*\\|[^|]*\\|)?$");
    private static final Pattern OPENS =   // also x = if …: an assigned if/case still ends with "end"
            Pattern.compile("^(if|unless|case|begin|while|until)\\b.*|.*[=(]\\s*(if|unless|case|begin)\\b(?!:).*|.*\\bdo(\\s*\\|[^|]*\\|)?$");
    private static final Pattern MODIFIER = Pattern.compile("\\s(if|unless)\\b");
    private static final Pattern HEREDOC = Pattern.compile("<<[~-]?([\"']?)([A-Za-z_]\\w*)\\1");
    private static final Pattern OPTION = Pattern.compile("(?:\\b(\\w+):(?!:)|:(\\w+)\\s*=>)\\s*");
    private static final Pattern NAMES = Pattern.compile(":(\\w+)|\"([^\"]*)\"|'([^']*)'");
    private static final Set<String> SHIPPED = Set.of("default", "production");

    /** A block opened by "do" or "if": what it says about the gems inside (null / false where it says nothing). */
    private record Block(Boolean dev, String source, String git, String github, boolean path) {
        static final Block PLAIN = new Block(null, null, null, null, false);
    }

    private RubyFiles() {}

    /**
     * gem lines, group blocks and options, github:/git:/path:/source:, source blocks and gemspec.
     * shortcut: a line scanner for the usual Gemfile shapes, not Ruby; lines it can't follow are skipped.
     */
    static Parsed parse(String text) {
        List<Dependency> deps = new ArrayList<>();
        List<Unmapped> unread = new ArrayList<>();
        Deque<Block> blocks = new ArrayDeque<>();
        String[] lines = text.split("\\R");
        for (int i = 0; i < lines.length; i++) {
            if (lines[i].startsWith("=begin")) {   // a block comment, up to =end (if there is one)
                int end = closing(lines, i, l -> l.startsWith("=end"));
                if (end >= 0) i = end;
                continue;
            }
            String line = PythonFiles.withoutComment(lines[i]).strip();
            Matcher here = HEREDOC.matcher(masked(line));
            if (here.find()) {   // the heredoc's text is a string, up to its closing word
                String tag = line.substring(here.start(2), here.end(2));
                int end = closing(lines, i, l -> l.strip().equals(tag));
                if (end >= 0) {   // no closing word: not a heredoc after all (x <<File…), so nothing is skipped
                    i = end;
                    line = line.substring(0, here.start());
                }
            }
            while (line.endsWith(",") && i + 1 < lines.length) {   // a call continued on the next line
                line += " " + PythonFiles.withoutComment(lines[++i]).strip();
            }
            handle(line, blocks, deps, unread);
        }
        return new Parsed("rubygems", deps, unread);
    }

    /** The first line after start that closes, or -1 if none does. */
    private static int closing(String[] lines, int start, java.util.function.Predicate<String> closes) {
        for (int j = start + 1; j < lines.length; j++) {
            if (closes.test(lines[j])) return j;
        }
        return -1;
    }

    private static void handle(String line, Deque<Block> blocks, List<Dependency> deps, List<Unmapped> unread) {
        if (line.equals("end") || line.startsWith("end ") || line.startsWith("end)")) {
            blocks.pollFirst();
            return;
        }
        if (ENDS_BLOCK.matcher(masked(line)).matches()) {   // opened and closed on one line: group :test do gem "x" end
            Matcher one = ONE_LINE.matcher(line);
            if (one.matches() && !one.group(1).isBlank()) {
                boolean opened = open(one.group(1).strip(), blocks);
                handle(one.group(2), blocks, deps, unread);
                if (opened) blocks.pollFirst();
            }
            return;
        }
        Matcher m = GEM.matcher(line);
        if (m.matches()) {
            gem(m.group(2), m.group(3), blocks, deps, unread);
            if (ENDS_DO.matcher(masked(m.group(3))).matches()) blocks.push(Block.PLAIN);   // gem "x" do … end
        } else if (line.equals("gemspec") || line.startsWith("gemspec ") || line.startsWith("gemspec(")) {
            unread.add(new Unmapped(new Dependency("gemspec", "", false), GEMSPEC));
        } else {
            open(line, blocks);
        }
    }

    /** Pushes the block line opens, if it opens one. */
    private static boolean open(String line, Deque<Block> blocks) {
        Matcher m = GROUP.matcher(line);
        if (m.matches()) {
            blocks.push(new Block(dev(m.group(1)), null, null, null, false));
        } else if ((m = WHERE_BLOCK.matcher(line)).matches()) {
            String value = m.group(3);
            blocks.push(switch (m.group(1)) {
                case "source" -> new Block(null, value, null, null, false);
                case "git" -> new Block(null, null, value, null, false);
                case "github" -> new Block(null, null, null, value, false);
                default -> new Block(null, null, null, null, true);
            });
        } else if (OPENS.matcher(masked(line)).matches()) {   // "if" inside a string opens nothing
            blocks.push(Block.PLAIN);
        } else {
            return false;
        }
        return true;
    }

    private static void gem(String name, String rest, Deque<Block> blocks, List<Dependency> deps, List<Unmapped> unread) {
        Matcher modifier = MODIFIER.matcher(masked(rest));
        if (modifier.find()) rest = rest.substring(0, modifier.start());   // gem "x" if …: the condition isn't an option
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
        boolean path = options.containsKey("path");
        for (Block b : blocks) {   // innermost first; the gem's own options win
            if (github != null || git != null || path) break;
            github = b.github();
            git = b.git();
            path = b.path();
        }
        if (github != null) {
            deps.add(new Dependency(name, "https://github.com/" + github, dev));
        } else if (git != null) {
            if (PythonFiles.gitHubRepo(git) != null) deps.add(new Dependency(name, git, dev));
            else unread.add(new Unmapped(new Dependency(name, "", dev), NpmRegistry.NON_REGISTRY));
        } else if (path) {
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
