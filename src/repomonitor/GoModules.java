package repomonitor;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Go modules: reads go.mod and finds each module's GitHub repo. */
final class GoModules {

    static final String LOCAL = "replaced by a local folder";

    /**
     * The direct requirements of a go.mod, as text. "// indirect" ones are skipped (go.mod lists every
     * transitive module); a replace swaps in the module that actually ships.
     */
    static Dependencies.Parsed parse(String text) {
        List<String[]> requires = new ArrayList<>();          // {path, version}
        Map<String, String[]> replaces = new LinkedHashMap<>(); // old path -> {new path, new version or ""}
        String block = null;                                   // directive of the open "( … )" block
        for (String raw : text.split("\\R")) {
            int comment = raw.indexOf("//");
            boolean indirect = comment >= 0 && raw.substring(comment + 2).strip().startsWith("indirect");
            String line = (comment >= 0 ? raw.substring(0, comment) : raw).strip();
            if (line.isEmpty()) continue;
            if (block != null && line.equals(")")) {
                block = null;
                continue;
            }
            List<String> f = new ArrayList<>(List.of(line.replace("\"", "").split("\\s+")));
            if (block == null) {
                String directive = f.remove(0);
                if (f.size() == 1 && f.get(0).equals("(")) {
                    block = directive;
                    continue;
                }
                if (!f.isEmpty() && f.get(f.size() - 1).equals("(")) f.remove(f.size() - 1);
                handle(directive, f, indirect, requires, replaces);
            } else {
                handle(block, f, indirect, requires, replaces);
            }
        }
        List<Dependencies.Dependency> deps = new ArrayList<>();
        List<Dependencies.Unmapped> unread = new ArrayList<>();
        for (String[] r : requires) {
            String[] to = replaces.get(r[0]);
            if (to == null) {
                deps.add(new Dependencies.Dependency(r[0], r[1], false));
            } else if (to[0].startsWith(".") || to[0].startsWith("/")) {   // Go's rule for a folder path
                unread.add(new Dependencies.Unmapped(new Dependencies.Dependency(r[0], r[1], false), LOCAL));
            } else {
                deps.add(new Dependencies.Dependency(to[0], to[1].isEmpty() ? r[1] : to[1], false));
            }
        }
        return new Dependencies.Parsed("go", deps, unread);
    }

    /** One require or replace entry (fields without the directive); other directives are ignored. */
    private static void handle(String directive, List<String> f, boolean indirect, List<String[]> requires,
                               Map<String, String[]> replaces) {
        if (directive.equals("require") && f.size() >= 2 && !indirect) {
            requires.add(new String[] {f.get(0), f.get(1)});
        } else if (directive.equals("replace")) {
            int arrow = f.indexOf("=>");
            if (arrow < 1 || arrow + 1 >= f.size()) return;
            // shortcut: a versioned left side ("a v1.2.0 => …") is applied to any version, go.mod requires only one
            replaces.put(f.get(0), new String[] {f.get(arrow + 1), arrow + 2 < f.size() ? f.get(arrow + 2) : ""});
        }
    }
}
