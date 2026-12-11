package repomonitor;

import java.io.IOException;
import java.nio.charset.MalformedInputException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Lock files: the version of each dependency that is installed, and the packages the dependencies pull in. */
final class LockFiles {

    /** A package the dependencies pull in. via: the direct dependencies whose tree holds it (empty = not recorded). */
    record Locked(String name, String version, List<String> via, boolean dev) {}

    /** What a lock file says. direct: manifest name to locked version. note: a problem, or why it isn't read (else null). */
    record Lock(String file, Map<String, String> direct, List<Locked> transitive, String note) {
        static Lock problem(String file, String note) {
            return new Lock(file, Map.of(), List.of(), note);
        }
    }

    /** One installed package in a lock file's graph; deps are the ids of the packages it needs. */
    record Node(String name, String version, List<String> deps) {}

    private LockFiles() {}

    /** The lock file beside the manifest, read; null when there is none and nothing to say. */
    static Lock near(Path manifest, Dependencies.Parsed parsed) throws IOException {
        Path dir = manifest.toAbsolutePath().getParent();
        String name = manifest.getFileName().toString();
        switch (name.toLowerCase(Locale.ROOT)) {
            case "package.json" -> {
                for (String lock : List.of("package-lock.json", "npm-shrinkwrap.json")) {
                    Path p = dir.resolve(lock);
                    if (Files.isRegularFile(p)) return read(p, name, text -> npm(text, parsed.deps(), lock));
                }
                Path at = dir;
                for (int up = 0; up <= 3 && at != null; up++, at = at.getParent()) {   // pnpm and Yarn workspaces lock at the root
                    Path pnpm = at.resolve("pnpm-lock.yaml");
                    if (Files.isRegularFile(pnpm) && (up == 0 || declaresWorkspace(at, "pnpm-lock.yaml"))) {
                        String importer = at.relativize(dir).toString().replace('\\', '/');
                        return read(pnpm, name, text -> pnpm(text, importer.isEmpty() ? "." : importer, parsed.deps()));
                    }
                    Path yarn = at.resolve("yarn.lock");
                    if (Files.isRegularFile(yarn) && (up == 0 || declaresWorkspace(at, "yarn.lock"))) {
                        java.util.Set<String> resolved = resolutions(at);
                        return read(yarn, name, text -> yarn(text, parsed.deps(), resolved));
                    }
                }
                return null;
            }
            case "cargo.toml" -> {
                Path at = dir;
                for (int up = 0; up <= 3 && at != null; up++, at = at.getParent()) {   // a workspace keeps one Cargo.lock at its root
                    Path p = at.resolve("Cargo.lock");
                    if (Files.isRegularFile(p) && (up == 0 || declaresWorkspace(at, "Cargo.lock"))) {
                        String root = cargoName(Files.readString(manifest, StandardCharsets.UTF_8));
                        return read(p, name, text -> cargo(text, root, parsed.deps()));
                    }
                }
                return null;
            }
            case "composer.json" -> {
                Path p = dir.resolve("composer.lock");
                return Files.isRegularFile(p) ? read(p, name, text -> composer(text, parsed.deps())) : null;
            }
            case "gemfile" -> {
                Path p = dir.resolve(name + ".lock");
                return Files.isRegularFile(p) ? read(p, name, text -> gemfile(text, parsed.deps())) : null;
            }
            case "pubspec.yaml" -> {
                Path p = dir.resolve("pubspec.lock");
                return Files.isRegularFile(p) ? read(p, name, text -> pubspec(text, parsed.deps())) : null;
            }
            case "pyproject.toml" -> {
                Path p = dir.resolve("poetry.lock");
                boolean poetry = Files.readString(manifest, StandardCharsets.UTF_8).lines().anyMatch(l -> l.strip().startsWith("[tool.poetry"));
                if (poetry) return Files.isRegularFile(p) ? read(p, name, text -> poetry(text, parsed.deps())) : null;
                Path at = dir;
                for (int up = 0; up <= 3 && at != null; up++, at = at.getParent()) {   // a uv workspace locks at its root
                    Path uv = at.resolve("uv.lock");
                    if (Files.isRegularFile(uv) && (up == 0 || declaresWorkspace(at, "uv.lock"))) {
                        return read(uv, name, text -> uv(text, parsed.deps()));
                    }
                }
                return null;
            }
            case "pipfile" -> {
                Path p = dir.resolve(name + ".lock");
                return Files.isRegularFile(p) ? read(p, name, text -> pipfile(text, parsed.deps())) : null;
            }
            default -> {
                return null;
            }
        }
    }

    interface Reader {
        Lock read(String text);
    }

    private static Lock read(Path lock, String manifest, Reader reader) throws IOException {
        String file = lock.getFileName().toString();
        String text;
        try {
            text = Files.readString(lock, StandardCharsets.UTF_8).replaceFirst("^\uFEFF", "");
        } catch (MalformedInputException e) {
            return Lock.problem(file, couldNot(file, "it isn't UTF-8 text", manifest));
        } catch (IOException e) {   // locked while npm writes it, no permission: the run carries on without it
            String why = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            return Lock.problem(file, couldNot(file, why.replace("error: ", "").replaceAll("[.\\s]+$", ""), manifest));
        }
        return read(file, manifest, reader, text);
    }

    /** The keys of folder's package.json "resolutions"; none when it has none or can't be read. */
    private static java.util.Set<String> resolutions(Path folder) {
        try {
            if (Json.at(Json.parse(Files.readString(folder.resolve("package.json"), StandardCharsets.UTF_8)), "resolutions") instanceof Map<?, ?> r) {
                java.util.Set<String> keys = new java.util.HashSet<>();
                r.keySet().forEach(k -> keys.add(k.toString()));
                return keys;
            }
        } catch (IOException | RuntimeException e) {
            // no resolutions we can read: no fallback
        }
        return java.util.Set.of();
    }

    /** Whether folder sets up a workspace, so its lock file also covers the projects below it. */
    private static boolean declaresWorkspace(Path folder, String lockName) {
        try {
            return switch (lockName) {
                case "pnpm-lock.yaml" -> Files.isRegularFile(folder.resolve("pnpm-workspace.yaml"));
                case "yarn.lock" -> Files.readString(folder.resolve("package.json"), StandardCharsets.UTF_8).contains("\"workspaces\"");
                case "uv.lock" -> Files.readString(folder.resolve("pyproject.toml"), StandardCharsets.UTF_8).lines()
                        .anyMatch(l -> l.strip().startsWith("[tool.uv.workspace]"));
                case "Cargo.lock" -> Files.readString(folder.resolve("Cargo.toml"), StandardCharsets.UTF_8).lines()
                        .anyMatch(l -> l.strip().startsWith("[workspace]"));
                default -> false;
            };
        } catch (IOException | RuntimeException e) {   // missing or unreadable: not a workspace we can tell
            return false;
        }
    }

    /** reader's lock, or a note when the text can't be read. */
    static Lock read(String file, String manifest, Reader reader, String text) {
        try {
            return reader.read(text);
        } catch (RuntimeException e) {
            return Lock.problem(file, couldNot(file, why(e), manifest));
        } catch (StackOverflowError e) {   // a recursive reader on absurdly deep nesting
            return Lock.problem(file, couldNot(file, "it is nested too deeply", manifest));
        }
    }

    static String couldNot(String file, String why, String manifest) {
        return file + " couldn't be read (" + why + "); versions from " + manifest;
    }

    private static String why(RuntimeException e) {
        String m = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
        return m.replace("error: ", "").replaceAll("[.\\s]+$", "");
    }

    // ---------- npm ----------

    static Lock npm(String text, List<Dependencies.Dependency> direct) {
        return npm(text, direct, "package-lock.json");
    }

    static Lock npm(String text, List<Dependencies.Dependency> direct, String file) {
        Object root;
        try {
            root = Json.parse(text);
        } catch (RuntimeException e) {
            return Lock.problem(file, couldNot(file, why(e), "package.json"));
        }
        int version = Json.integer(root, "lockfileVersion");
        if (version == 1) {
            return Lock.problem(file, file + " is lockfileVersion 1, which isn't read; npm 7 or later writes a newer one");
        }
        if (!(Json.at(root, "packages") instanceof Map<?, ?> packages)) {
            return Lock.problem(file, couldNot(file, "it has no \"packages\" section", "package.json"));
        }
        Map<String, Object> entries = new LinkedHashMap<>();
        packages.forEach((k, v) -> {
            String key = k.toString();
            if (key.isEmpty() || !key.contains("node_modules/") || Json.bool(v, "link")) return;
            String resolved = Json.str(v, "resolved");
            if (!resolved.isEmpty() && !resolved.startsWith("http")) return;   // git, file: and other non-registry sources
            if (Json.str(v, "version").isEmpty()) return;
            entries.put(key, v);
        });
        Map<String, Node> nodes = new LinkedHashMap<>();
        entries.forEach((key, v) -> {
            List<String> deps = new ArrayList<>();
            for (String section : List.of("dependencies", "optionalDependencies", "peerDependencies")) {
                if (Json.at(v, section) instanceof Map<?, ?> m) {
                    for (Object d : m.keySet()) {
                        String id = resolveNpm(key, d.toString(), entries.keySet());
                        if (id != null) deps.add(id);
                    }
                }
            }
            String folder = key.substring(key.lastIndexOf("node_modules/") + "node_modules/".length());
            String real = Json.str(v, "name");   // set for an alias such as "string-width-cjs": "npm:string-width@4"
            nodes.put(key, new Node(real.isEmpty() ? folder : real, Json.str(v, "version"), deps));
        });
        Map<String, String> ids = new LinkedHashMap<>();
        for (Dependencies.Dependency d : direct) {
            if (nodes.containsKey("node_modules/" + d.name())) ids.put(d.name(), "node_modules/" + d.name());
        }
        return npmStyle(file, nodes, direct, ids);
    }

    /** As withDirect(), for npm-style names: an alias's version belongs to another package, so it gets none. */
    private static Lock npmStyle(String file, Map<String, Node> nodes, List<Dependencies.Dependency> direct, Map<String, String> ids) {
        Lock lock = withDirect(file, nodes, direct, ids);
        Map<String, String> versions = new LinkedHashMap<>(lock.direct());
        ids.forEach((name, id) -> {
            if (!nodes.get(id).name().equals(name)) versions.remove(name);
        });
        return new Lock(file, versions, lock.transitive(), null);
    }

    /** Node's lookup: the nearest node_modules folder above the package that has the dependency. */
    private static String resolveNpm(String from, String dep, Set<String> present) {
        String at = from;
        while (true) {
            String candidate = (at.isEmpty() ? "" : at + "/") + "node_modules/" + dep;
            if (present.contains(candidate)) return candidate;
            if (at.isEmpty()) return null;
            int cut = at.lastIndexOf("/node_modules/");
            at = cut < 0 ? "" : at.substring(0, cut);
        }
    }

    // ---------- pnpm ----------

    static Lock pnpm(String text, String importer, List<Dependencies.Dependency> direct) {
        Map<String, Object> root = yaml(text);
        if (!root.containsKey("lockfileVersion")) {
            return Lock.problem("pnpm-lock.yaml", couldNot("pnpm-lock.yaml", "it has no lockfileVersion", "package.json"));
        }
        // a workspace lists each project under importers; a single project (lockfile v6) keeps its own at the top
        Object project = root.get("importers") instanceof Map<?, ?> importers ? importers.get(importer)
                : importer.equals(".") ? root : null;
        if (!(project instanceof Map<?, ?> own)) {
            return Lock.problem("pnpm-lock.yaml", couldNot("pnpm-lock.yaml", "it has no entry for " + importer, "package.json"));
        }
        Map<String, Node> nodes = new LinkedHashMap<>();
        if (root.get("importers") instanceof Map<?, ?> importers) {   // workspace projects, reached through link: (walked, not checked)
            importers.forEach((path, v) -> {
                List<String> deps = new ArrayList<>();
                for (String section : List.of("dependencies", "devDependencies", "optionalDependencies")) {
                    if (v instanceof Map<?, ?> m && m.get(section) instanceof Map<?, ?> d) {
                        d.forEach((name, e) -> {
                            String to = pnpmId(name.toString(), pnpmVersion(e), path.toString());
                            if (to != null) deps.add(to);
                        });
                    }
                }
                nodes.put("importer:" + path, new Node(path.toString(), "", deps));
            });
        }
        Object graph = root.get("snapshots") instanceof Map<?, ?> snapshots ? snapshots : root.get("packages");   // v9 : v6
        if (graph instanceof Map<?, ?> entries) {
            entries.forEach((k, v) -> {
                String id = pnpmKey(k.toString());
                List<String> deps = new ArrayList<>();
                for (String section : List.of("dependencies", "optionalDependencies")) {
                    if (v instanceof Map<?, ?> m && m.get(section) instanceof Map<?, ?> d) {
                        d.forEach((name, version) -> {
                            String to = pnpmId(name.toString(), version.toString(), null);
                            if (to != null) deps.add(to);
                        });
                    }
                }
                int at = id.replaceFirst("\\(.*$", "").lastIndexOf('@');
                String version = id.substring(at + 1).replaceFirst("\\(.*$", "");
                nodes.put(id, new Node(id.substring(0, at), version.matches("\\d.*") ? version : "", deps));
            });
        }
        Map<String, String> ids = new LinkedHashMap<>();
        for (Dependencies.Dependency d : direct) {
            for (String section : List.of("dependencies", "devDependencies", "optionalDependencies")) {
                if (own.get(section) instanceof Map<?, ?> m && m.get(d.name()) != null) {
                    String id = pnpmId(d.name(), pnpmVersion(m.get(d.name())), importer);
                    if (id != null && nodes.containsKey(id)) ids.put(d.name(), id);
                }
            }
        }
        return npmStyle("pnpm-lock.yaml", nodes, direct, ids);
    }

    /** A v6 key "/name@1.0.0(peer@2)" or v5 "/name/1.0.0" as "name@1.0.0(peer@2)". */
    private static String pnpmKey(String key) {
        String k = key.startsWith("/") ? key.substring(1) : key;
        if (k.replaceFirst("\\(.*$", "").lastIndexOf('@') > 0) return k;
        int slash = k.lastIndexOf('/');
        return slash > 0 ? k.substring(0, slash) + "@" + k.substring(slash + 1) : k;
    }

    /** An importer's dependency entry: {specifier, version} (v6, v9) or the bare version (v5). */
    private static String pnpmVersion(Object entry) {
        return entry instanceof Map<?, ?> e ? String.valueOf(e.get("version")) : String.valueOf(entry);
    }

    /**
     * A dependency's node id: "name@version(peers)", an alias's target ("real@version"), "name@file:path" for a local
     * package, or "importer:path" for a link: to a workspace project (from is the linking importer; null: not followed).
     */
    private static String pnpmId(String name, String version, String from) {
        if (version.startsWith("link:")) {
            if (from == null) return null;
            String path = java.nio.file.Path.of(from).resolve(version.substring(5)).normalize().toString().replace('\\', '/');
            return "importer:" + (path.isEmpty() ? "." : path);
        }
        if (version.startsWith("file:") || version.matches("\\d.*")) return name + "@" + version;
        return pnpmKey(version);   // "string-width@4.2.3" (an alias) or "/name@1.0.0" (v6)
    }

    /**
     * A tiny reader for the machine-written YAML of lock files: nested "key: value" maps by indentation, quoted keys
     * and values unquoted; flow values ({...}, [...]) stay text and list items are skipped.
     */
    static Map<String, Object> yaml(String text) {
        Map<String, Object> root = new LinkedHashMap<>();
        ArrayDeque<Object[]> stack = new ArrayDeque<>();   // {indent, map}
        stack.push(new Object[]{-1, root});
        int block = -1;   // the indent of a key whose value is a block scalar (|-, >): its deeper lines are its text
        for (String raw : text.split("\\R")) {
            String line = raw.stripTrailing();
            String t = line.stripLeading();
            int indent = line.length() - t.length();
            if (block >= 0 && (t.isEmpty() || indent > block)) continue;
            block = -1;
            if (t.isEmpty() || t.startsWith("#") || t.startsWith("- ") || t.equals("-")) continue;
            String key;
            String rest;
            if (t.startsWith("\"") || t.startsWith("'")) {
                int end = t.indexOf(t.charAt(0), 1);
                if (end < 0) throw new IllegalArgumentException("unclosed quote");
                key = t.substring(1, end);
                rest = t.substring(end + 1);
                if (!rest.startsWith(":")) throw new IllegalArgumentException("expected ':' after " + key);
                rest = rest.substring(1);
            } else {
                int colon = t.endsWith(":") ? t.length() - 1 : t.indexOf(": ");
                if (colon < 0) throw new IllegalArgumentException("not a key: value line");
                key = t.substring(0, colon);
                rest = t.substring(colon + 1);
            }
            while ((int) stack.peek()[0] >= indent) stack.pop();
            @SuppressWarnings("unchecked") Map<String, Object> parent = (Map<String, Object>) stack.peek()[1];
            String value = rest.strip();
            if (value.matches("[|>][-+0-9]*")) block = indent;
            if (value.isEmpty()) {
                Map<String, Object> child = new LinkedHashMap<>();
                parent.put(key, child);
                stack.push(new Object[]{indent, child});
            } else {
                boolean quoted = value.length() > 1 && (value.startsWith("'") && value.endsWith("'") || value.startsWith("\"") && value.endsWith("\""));
                parent.put(key, quoted ? value.substring(1, value.length() - 1) : value);
            }
        }
        return root;
    }

    // ---------- yarn ----------

    static Lock yarn(String text, List<Dependencies.Dependency> direct) {
        return yarn(text, direct, java.util.Set.of());
    }

    // forcedNames: the keys of the root package.json's "resolutions", such as "ms", "a/ms" or a glob ending in "/ms"
    static Lock yarn(String text, List<Dependencies.Dependency> direct, java.util.Set<String> forcedNames) {
        boolean berry = text.lines().anyMatch(l -> l.equals("__metadata:"));   // Yarn 2+: YAML, keys like "name@npm:^1.0.0"
        Map<String, String> idOf = new LinkedHashMap<>();   // every "name@range" key to its entry's id (the first key)
        Map<String, Node> nodes = new LinkedHashMap<>();
        Map<String, List<String[]>> edges = new LinkedHashMap<>();   // id to {name, range} pairs
        if (berry) {
            yaml(text).forEach((key, value) -> {
                if (key.equals("__metadata") || !(value instanceof Map<?, ?> e)) return;
                List<String> keys = List.of(key.split(",\\s*"));
                String id = keys.get(0);
                keys.forEach(k -> idOf.put(k, id));
                String resolution = String.valueOf(e.get("resolution"));
                int npm = resolution.lastIndexOf("@npm:");
                String name = npm > 0 ? resolution.substring(0, npm) : yarnName(id);
                nodes.put(id, new Node(name, npm > 0 ? resolution.substring(npm + 5) : "", new ArrayList<>()));
                List<String[]> out = new ArrayList<>();
                for (String section : List.of("dependencies", "optionalDependencies")) {
                    if (e.get(section) instanceof Map<?, ?> deps) deps.forEach((n, r) -> out.add(new String[]{n.toString(), r.toString()}));
                }
                edges.put(id, out);
            });
        } else {
            String id = null;
            String section = "";
            Map<String, String> resolvedOf = new LinkedHashMap<>();
            for (String raw : text.split("\\R")) {
                String line = raw.stripTrailing();
                String t = line.strip();
                if (t.isEmpty() || t.startsWith("#")) continue;
                int indent = line.length() - line.stripLeading().length();
                if (indent == 0) {
                    if (!t.endsWith(":")) throw new IllegalArgumentException("unexpected line \"" + (t.length() > 40 ? t.substring(0, 40) : t) + "\"");
                    List<String> keys = new ArrayList<>();
                    for (String k : t.substring(0, t.length() - 1).split(",\\s*")) keys.add(unquote(k.strip()));
                    id = keys.get(0);
                    for (String k : keys) idOf.put(k, id);
                    nodes.put(id, new Node(yarnName(id), "", new ArrayList<>()));
                    edges.put(id, new ArrayList<>());
                    section = "";
                } else if (id != null && indent == 2) {
                    section = t.endsWith(":") ? t.substring(0, t.length() - 1) : "";
                    if (t.startsWith("resolved ")) resolvedOf.put(id, unquote(t.substring(9).strip()));
                    if (t.startsWith("version ")) nodes.put(id, new Node(nodes.get(id).name(), unquote(t.substring(8).strip()), nodes.get(id).deps()));
                } else if (id != null && indent == 4 && (section.equals("dependencies") || section.equals("optionalDependencies"))) {
                    String name = t.startsWith("\"") ? t.substring(1, t.indexOf('"', 1)) : t.split("\\s+")[0];
                    String range = unquote(t.substring(t.startsWith("\"") ? t.indexOf('"', 1) + 1 : name.length()).strip());
                    edges.get(id).add(new String[]{name, range});
                }
            }
            // only registry packages are checked: a registry tarball's URL has "/-/" (git, codeload, file: and link: don't)
            for (Map.Entry<String, Node> n : new ArrayList<>(nodes.entrySet())) {
                String range = n.getKey().substring(n.getKey().indexOf('@', 1) + 1);
                String resolved = resolvedOf.getOrDefault(n.getKey(), "");
                boolean registry = !range.matches("(file|link|git|github|http|https|workspace|portal|patch)[:+].*|[^@][^:]*/.*")
                        && (resolved.isEmpty() || resolved.contains("/-/")) && n.getValue().version().matches("\\d.*");
                if (!registry) nodes.put(n.getKey(), new Node(n.getValue().name(), "", n.getValue().deps()));
            }
        }
        if (nodes.isEmpty()) return Lock.problem("yarn.lock", couldNot("yarn.lock", "it lists no packages", "package.json"));
        edges.forEach((id, list) -> {
            for (String[] e : list) {
                String to = idOf.get(yarnKey(e[0], e[1], berry));
                if (to != null) nodes.get(id).deps().add(to);
            }
        });
        Map<String, String> ids = new LinkedHashMap<>();
        for (Dependencies.Dependency d : direct) {
            String id = idOf.get(yarnKey(d.name(), d.spec(), berry));
            // filed under the range "resolutions" forces: the lock's only entry for the package. Only then: a classic
            // yarn.lock leaves out sibling workspaces, so another package's registry entry of the same name isn't ours
            boolean forced = forcedNames.stream().anyMatch(k -> k.equals(d.name()) || k.endsWith("/" + d.name()));
            if (id == null && forced) id = onlyOne(new ArrayList<>(nodes.keySet()), k -> nodes.get(k).name().equals(d.name()));
            if (id != null) ids.put(d.name(), id);
        }
        return npmStyle("yarn.lock", nodes, direct, ids);
    }

    /** The key a dependency's range is filed under: "name@range", or in Yarn 2+ "name@npm:range" when it has no protocol. */
    private static String yarnKey(String name, String range, boolean berry) {
        return name + "@" + (berry && !range.contains(":") ? "npm:" + range : range);
    }

    /** The package a yarn key names: "@s/n@^1" is @s/n; an alias "sw@npm:string-width@^4" is string-width. */
    private static String yarnName(String key) {
        int at = key.indexOf('@', 1);
        String range = key.substring(at + 1);
        if (range.startsWith("npm:") && range.lastIndexOf('@') > 4) return range.substring(4, range.lastIndexOf('@'));
        return key.substring(0, at);
    }

    private static String unquote(String s) {
        return s.length() > 1 && s.startsWith("\"") && s.endsWith("\"") ? s.substring(1, s.length() - 1) : s;
    }

    /** The one distinct item matching, or null for none or several. */
    private static String onlyOne(List<String> items, java.util.function.Predicate<String> match) {
        List<String> found = items.stream().filter(match).distinct().toList();
        return found.size() == 1 ? found.get(0) : null;
    }

    // ---------- Cargo ----------

    /** The [package] name in a Cargo.toml, or "" (a virtual workspace manifest has none). */
    static String cargoName(String manifest) {
        String section = "";
        for (String raw : manifest.split("\\R")) {
            String line = PythonFiles.withoutComment(raw).strip();
            if (line.startsWith("[")) section = line;
            else if (section.equals("[package]") && line.matches("name\\s*=.*")) {
                List<String> v = PythonFiles.strings(line.substring(line.indexOf('=') + 1));
                return v.isEmpty() ? "" : v.get(0);
            }
        }
        return "";
    }

    static Lock cargo(String text, String rootName, List<Dependencies.Dependency> direct) {
        List<Map<String, String>> packages = tables(text, "package");
        if (packages.isEmpty()) return Lock.problem("Cargo.lock", couldNot("Cargo.lock", "it has no [[package]] entries", "Cargo.toml"));
        Map<String, List<String>> byName = new LinkedHashMap<>();   // crate key to its ids ("name version")
        for (Map<String, String> p : packages) {
            byName.computeIfAbsent(Dependencies.key("cargo", p.getOrDefault("name", "")), k -> new ArrayList<>())
                  .add(p.getOrDefault("name", "") + " " + p.getOrDefault("version", ""));
        }
        Map<String, Node> nodes = new LinkedHashMap<>();
        Map<String, String> root = null;
        List<String> localDeps = new ArrayList<>();   // what the workspace's own crates name, for a lock with no root entry
        for (Map<String, String> p : packages) {
            String n = p.getOrDefault("name", ""), v = p.getOrDefault("version", "");
            if (n.isEmpty() || v.isEmpty()) continue;
            String source = p.getOrDefault("source", "");
            if (source.isEmpty() && n.equals(rootName)) root = p;
            List<String> deps = new ArrayList<>();
            for (String d : PythonFiles.strings(p.getOrDefault("dependencies", ""))) {
                String id = cargoId(d, byName);
                if (id != null) deps.add(id);
            }
            if (source.isEmpty()) localDeps.addAll(deps);
            // a crate from a path or git is walked through but not checked: only registry crates are on crates.io
            nodes.put(n + " " + v, new Node(n, source.startsWith("registry+") || source.startsWith("sparse+") ? v : "", deps));
        }
        Map<String, String> ids = new LinkedHashMap<>();
        for (Dependencies.Dependency d : direct) {
            String id = null;
            String key = Dependencies.key("cargo", d.name());
            if (root != null) {
                for (String s : PythonFiles.strings(root.getOrDefault("dependencies", ""))) {
                    if (Dependencies.key("cargo", s.split(" ")[0]).equals(key)) id = cargoId(s, byName);
                }
            } else {
                id = onlyOne(localDeps, e -> Dependencies.key("cargo", e.split(" ")[0]).equals(key));
                if (id == null && byName.getOrDefault(key, List.of()).size() == 1) id = byName.get(key).get(0);
            }
            if (id != null && nodes.containsKey(id)) ids.put(d.name(), id);
        }
        return withDirect("Cargo.lock", nodes, direct, ids);
    }

    /** "name", "name version" or "name version (source)" to the id "name version". */
    private static String cargoId(String dep, Map<String, List<String>> byName) {
        String[] parts = dep.split(" ");
        if (parts.length >= 2) return parts[0] + " " + parts[1];
        List<String> ids = byName.getOrDefault(Dependencies.key("cargo", parts[0]), List.of());
        return ids.isEmpty() ? null : ids.get(0);
    }

    /** The key = value lines of each [[name]] table; lines of a [name.sub] table are stored as "sub.key". */
    static List<Map<String, String>> tables(String text, String name) {
        List<Map<String, String>> out = new ArrayList<>();
        Map<String, String> current = null;
        String sub = "";
        StringBuilder pending = null;
        String pendingKey = null;
        for (String raw : text.split("\\R")) {
            String line = PythonFiles.withoutComment(raw).strip();
            if (pending != null) {
                pending.append(' ').append(line);
                if (!PythonFiles.unbalanced(pending)) {
                    current.put(pendingKey, pending.toString());
                    pending = null;
                }
                continue;
            }
            if (line.startsWith("[")) {
                if (line.equals("[[" + name + "]]")) {
                    current = new LinkedHashMap<>();
                    out.add(current);
                    sub = "";
                } else if (current != null && line.startsWith("[" + name + ".") && !line.startsWith("[[")) {
                    sub = line.substring(name.length() + 2, line.length() - 1) + ".";
                } else {
                    current = null;
                }
                continue;
            }
            if (current == null) continue;
            java.util.regex.Matcher m = PythonFiles.ENTRY.matcher(line);
            if (!m.matches()) continue;
            String key = sub + m.group(1).replaceAll("^[\"']|[\"']$", "");
            String value = m.group(2);
            if (PythonFiles.unbalanced(value)) {
                pending = new StringBuilder(value);
                pendingKey = key;
            } else {
                List<String> strings = PythonFiles.strings(value);
                current.put(key, value.startsWith("[") || value.startsWith("{") || strings.isEmpty() ? value : strings.get(0));
            }
        }
        if (pending != null) throw new IllegalArgumentException("it ends in the middle of a value");
        return out;
    }

    // ---------- Composer ----------

    static Lock composer(String text, List<Dependencies.Dependency> direct) {
        Object root;
        try {
            root = Json.parse(text);
        } catch (RuntimeException e) {
            return Lock.problem("composer.lock", couldNot("composer.lock", why(e), "composer.json"));
        }
        Map<String, Node> nodes = new LinkedHashMap<>();
        for (String section : List.of("packages", "packages-dev")) {
            if (!(Json.at(root, section) instanceof List<?> list)) continue;
            for (Object p : list) {
                String n = Json.str(p, "name");
                if (n.isEmpty()) continue;
                List<String> deps = new ArrayList<>();
                if (Json.at(p, "require") instanceof Map<?, ?> req) {
                    for (Object r : req.keySet()) {
                        if (r.toString().contains("/")) deps.add(r.toString().toLowerCase(Locale.ROOT));   // php, ext-*, lib-* have no "/"
                    }
                }
                boolean path = Json.str(p, "dist", "type").equals("path");
                nodes.put(n.toLowerCase(Locale.ROOT), new Node(n, path ? "" : Json.str(p, "version"), deps));
            }
        }
        if (nodes.isEmpty() && !(Json.at(root, "packages") instanceof List<?>)) {
            return Lock.problem("composer.lock", couldNot("composer.lock", "it has no \"packages\" section", "composer.json"));
        }
        Map<String, String> ids = new LinkedHashMap<>();
        for (Dependencies.Dependency d : direct) {
            String id = d.name().toLowerCase(Locale.ROOT);
            if (nodes.containsKey(id)) ids.put(d.name(), id);
        }
        return withDirect("composer.lock", nodes, direct, ids);
    }

    // ---------- Gemfile.lock ----------

    private static final java.util.regex.Pattern GEM_SPEC = java.util.regex.Pattern.compile("^ {4}(\\S+) \\(([^)]+)\\)$");
    private static final java.util.regex.Pattern GEM_DEP = java.util.regex.Pattern.compile("^ {6}(\\S+)( \\(.*\\))?$");

    static Lock gemfile(String text, List<Dependencies.Dependency> direct) {
        if (text.lines().noneMatch(l -> l.strip().equals("DEPENDENCIES"))) throw new IllegalArgumentException("it ends early");
        Map<String, String> versions = new LinkedHashMap<>();   // gem to version ("" = from git or a path)
        Map<String, List<String>> deps = new LinkedHashMap<>();
        String section = "";
        String gem = null;
        for (String line : text.split("\\R")) {
            if (!line.isEmpty() && !line.startsWith(" ")) {
                section = line.strip();
                gem = null;
                continue;
            }
            if (!section.equals("GEM") && !section.equals("GIT") && !section.equals("PATH")) continue;
            java.util.regex.Matcher spec = GEM_SPEC.matcher(line);
            java.util.regex.Matcher dep = GEM_DEP.matcher(line);
            if (spec.matches()) {
                gem = spec.group(1);
                // a platform build such as 1.16.0-x86_64-linux is the gem's 1.16.0; RubyGems pre-releases use "." not "-"
                versions.putIfAbsent(gem, section.equals("GEM") ? spec.group(2).replaceFirst("-.*$", "") : "");
                deps.putIfAbsent(gem, new ArrayList<>());
            } else if (dep.matches() && gem != null && !deps.get(gem).contains(dep.group(1))) {
                deps.get(gem).add(dep.group(1));
            }
        }
        if (versions.isEmpty()) return Lock.problem("Gemfile.lock", couldNot("Gemfile.lock", "it lists no gems", "Gemfile"));
        Map<String, Node> nodes = new LinkedHashMap<>();
        versions.forEach((g, v) -> nodes.put(g, new Node(g, v, deps.get(g))));
        Map<String, String> ids = new LinkedHashMap<>();
        for (Dependencies.Dependency d : direct) if (nodes.containsKey(d.name())) ids.put(d.name(), d.name());
        return withDirect("Gemfile.lock", nodes, direct, ids);
    }

    // ---------- pubspec.lock ----------

    static Lock pubspec(String text, List<Dependencies.Dependency> direct) {
        record Entry(String dependency, String source, String version) {}
        Map<String, Entry> entries = new LinkedHashMap<>();
        boolean inPackages = false;
        String pkg = null;
        Map<String, String> fields = new LinkedHashMap<>();
        List<String> lines = new ArrayList<>(List.of(text.split("\\R")));
        lines.add("end:");
        for (String line : lines) {
            if (line.isBlank() || line.strip().startsWith("#")) continue;
            int indent = line.length() - line.stripLeading().length();
            if (indent <= 2 && pkg != null) {
                entries.put(pkg, new Entry(fields.getOrDefault("dependency", ""), fields.getOrDefault("source", ""),
                        fields.getOrDefault("version", "")));
                pkg = null;
                fields.clear();
            }
            if (indent == 0) inPackages = line.strip().equals("packages:");
            else if (inPackages && indent == 2 && line.strip().endsWith(":")) pkg = line.strip().replaceFirst(":$", "");
            else if (pkg != null && indent == 4 && line.contains(":")) {
                String key = line.strip().substring(0, line.strip().indexOf(':'));
                fields.put(key, line.substring(line.indexOf(':') + 1).strip().replaceAll("^\"|\"$", ""));
            }
        }
        if (entries.isEmpty()) return Lock.problem("pubspec.lock", couldNot("pubspec.lock", "it lists no packages", "pubspec.yaml"));
        Map<String, String> versions = new LinkedHashMap<>();
        for (Dependencies.Dependency d : direct) {
            Entry e = entries.get(d.name());
            if (e != null && e.source().equals("hosted") && !e.version().isEmpty()) versions.put(d.name(), e.version());
        }
        List<Locked> transitive = new ArrayList<>();   // pubspec.lock doesn't record who needs whom
        entries.forEach((n, e) -> {
            if (e.source().equals("hosted") && !e.version().isEmpty() && !e.dependency().startsWith("direct") && !versions.containsKey(n)) {
                transitive.add(new Locked(n, e.version(), List.of(), false));
            }
        });
        return new Lock("pubspec.lock", versions, transitive, null);
    }

    // ---------- Python ----------

    static Lock poetry(String text, List<Dependencies.Dependency> direct) {
        List<Map<String, String>> packages = tables(text, "package");
        if (packages.isEmpty()) return Lock.problem("poetry.lock", couldNot("poetry.lock", "it has no [[package]] entries", "pyproject.toml"));
        Map<String, Node> nodes = new LinkedHashMap<>();
        for (Map<String, String> p : packages) {
            String n = p.getOrDefault("name", "");
            if (n.isEmpty()) continue;
            List<String> deps = new ArrayList<>();
            p.keySet().forEach(k -> {
                if (k.startsWith("dependencies.")) deps.add(PythonFiles.normalize(k.substring("dependencies.".length())));
            });
            boolean registry = p.getOrDefault("source.type", "legacy").equals("legacy");   // git, directory, file, url: not on PyPI
            nodes.put(PythonFiles.normalize(n), new Node(n, registry ? p.getOrDefault("version", "") : "", deps));
        }
        Map<String, String> ids = new LinkedHashMap<>();
        for (Dependencies.Dependency d : direct) {
            if (nodes.containsKey(PythonFiles.normalize(d.name()))) ids.put(d.name(), PythonFiles.normalize(d.name()));
        }
        return withDirect("poetry.lock", nodes, direct, ids);
    }

    private static final java.util.regex.Pattern UV_NAME = java.util.regex.Pattern.compile("\\bname\\s*=\\s*\"([^\"]+)\"");
    private static final java.util.regex.Pattern UV_VERSION = java.util.regex.Pattern.compile("\\bversion\\s*=\\s*\"([^\"]+)\"");

    static Lock uv(String text, List<Dependencies.Dependency> direct) {
        List<Map<String, String>> packages = tables(text, "package");
        if (packages.isEmpty()) return Lock.problem("uv.lock", couldNot("uv.lock", "it has no [[package]] entries", "pyproject.toml"));
        Map<String, List<String>> byName = new LinkedHashMap<>();   // normalized name to its ids ("name version")
        for (Map<String, String> p : packages) {
            String n = PythonFiles.normalize(p.getOrDefault("name", ""));
            byName.computeIfAbsent(n, k -> new ArrayList<>()).add(n + " " + p.getOrDefault("version", ""));
        }
        Map<String, Node> nodes = new LinkedHashMap<>();
        List<String> localEdges = new ArrayList<>();   // what the project and its workspace members name
        for (Map<String, String> p : packages) {
            String n = p.getOrDefault("name", "");
            if (n.isEmpty()) continue;
            String source = p.getOrDefault("source", "");
            boolean project = source.matches(".*\\b(editable|virtual)\\s*=.*");   // the project or a workspace member
            boolean root = source.matches(".*\\b(editable|virtual)\\s*=\\s*\"\\.\".*");
            List<String> deps = new ArrayList<>();
            p.forEach((k, v) -> {
                // dev groups aren't installed with a package that depends on this one: only the workspace root's count
                if (k.equals("dependencies") || k.startsWith("optional-dependencies.") || root && k.startsWith("dev-dependencies.")) {
                    deps.addAll(uvEdges(v, byName));
                }
            });
            if (project) localEdges.addAll(deps);
            nodes.put(PythonFiles.normalize(n) + " " + p.getOrDefault("version", ""),
                    new Node(n, source.contains("registry") ? p.getOrDefault("version", "") : "", deps));
        }
        Map<String, String> ids = new LinkedHashMap<>();
        for (Dependencies.Dependency d : direct) {
            String key = PythonFiles.normalize(d.name());
            List<String> named = localEdges.stream().filter(e -> e.startsWith(key + " ")).distinct().toList();
            String id = named.size() == 1 ? named.get(0) : null;
            if (named.isEmpty() && byName.getOrDefault(key, List.of()).size() == 1) id = byName.get(key).get(0);
            if (id != null && nodes.containsKey(id)) ids.put(d.name(), id);
        }
        return withDirect("uv.lock", nodes, direct, ids);
    }

    /** The ids a list of inline tables such as [{ name = "x" }, { name = "y", version = "1.0" }] points at. */
    private static List<String> uvEdges(String value, Map<String, List<String>> byName) {
        List<String> out = new ArrayList<>();
        java.util.regex.Matcher m = UV_NAME.matcher(value);
        List<int[]> spans = new ArrayList<>();
        List<String> names = new ArrayList<>();
        while (m.find()) {
            spans.add(new int[]{m.end(), value.length()});
            names.add(PythonFiles.normalize(m.group(1)));
            if (spans.size() > 1) spans.get(spans.size() - 2)[1] = m.start();
        }
        for (int i = 0; i < names.size(); i++) {
            java.util.regex.Matcher v = UV_VERSION.matcher(value.substring(spans.get(i)[0], spans.get(i)[1]));
            List<String> known = byName.getOrDefault(names.get(i), List.of());
            if (v.find()) out.add(names.get(i) + " " + v.group(1));
            else if (!known.isEmpty()) out.add(known.get(0));
        }
        return out;
    }

    static Lock pipfile(String text, List<Dependencies.Dependency> direct) {
        Object root;
        try {
            root = Json.parse(text);
        } catch (RuntimeException e) {
            return Lock.problem("Pipfile.lock", couldNot("Pipfile.lock", why(e), "Pipfile"));
        }
        if (!(Json.at(root, "default") instanceof Map<?, ?>) && !(Json.at(root, "develop") instanceof Map<?, ?>)) {
            return Lock.problem("Pipfile.lock", couldNot("Pipfile.lock", "it has no \"default\" section", "Pipfile"));
        }
        Map<String, String> versions = new LinkedHashMap<>();   // normalized name to version, default before develop
        Map<String, String> names = new LinkedHashMap<>();
        Set<String> inDefault = new HashSet<>();
        for (String section : List.of("default", "develop")) {
            if (!(Json.at(root, section) instanceof Map<?, ?> m)) continue;
            m.forEach((k, v) -> {
                String version = Json.str(v, "version");
                if (!version.startsWith("==")) return;   // git, path and file entries have none
                String key = PythonFiles.normalize(k.toString());
                versions.putIfAbsent(key, version.substring(2).strip());
                names.putIfAbsent(key, k.toString());
                if (section.equals("default")) inDefault.add(key);
            });
        }
        Map<String, String> direct2 = new LinkedHashMap<>();
        Set<String> directKeys = new HashSet<>();
        for (Dependencies.Dependency d : direct) {
            String key = PythonFiles.normalize(d.name());
            directKeys.add(key);
            if (versions.containsKey(key)) direct2.put(d.name(), versions.get(key));
        }
        List<Locked> transitive = new ArrayList<>();   // Pipfile.lock doesn't record who needs whom
        versions.forEach((key, v) -> {
            if (!directKeys.contains(key)) transitive.add(new Locked(names.get(key), v, List.of(), !inDefault.contains(key)));
        });
        return new Lock("Pipfile.lock", direct2, transitive, null);
    }

    /** The lock with each direct dependency's version (when its node has one) and what they pull in. */
    private static Lock withDirect(String file, Map<String, Node> nodes, List<Dependencies.Dependency> direct, Map<String, String> ids) {
        Map<String, String> versions = new LinkedHashMap<>();
        ids.forEach((name, id) -> {
            if (!nodes.get(id).version().isEmpty()) versions.put(name, nodes.get(id).version());
        });
        return new Lock(file, versions, reachable(nodes, direct, ids), null);
    }

    // ---------- the graph ----------

    /**
     * Every package reachable from the direct dependencies (directIds: manifest name to node id), except the direct
     * nodes themselves and nodes without a version (walked through, not checked), in the order first found.
     * dev: reached only from dev dependencies.
     */
    static List<Locked> reachable(Map<String, Node> nodes, List<Dependencies.Dependency> direct, Map<String, String> directIds) {
        Set<String> directNodes = new HashSet<>(directIds.values());
        Map<String, List<String>> via = new LinkedHashMap<>();
        Map<String, Boolean> dev = new LinkedHashMap<>();
        for (Dependencies.Dependency d : direct) {
            String start = directIds.get(d.name());
            if (start == null) continue;
            Set<String> seen = new HashSet<>(Set.of(start));
            ArrayDeque<String> queue = new ArrayDeque<>(List.of(start));
            while (!queue.isEmpty()) {
                Node n = nodes.get(queue.poll());
                if (n == null) continue;
                for (String next : n.deps()) {
                    if (!nodes.containsKey(next) || !seen.add(next)) continue;
                    queue.add(next);
                    Node found = nodes.get(next);
                    if (directNodes.contains(next) || found.version().isEmpty()) continue;
                    String key = found.name() + "@" + found.version();   // npm can hold the same version in several folders
                    List<String> names = via.computeIfAbsent(key, k -> new ArrayList<>());
                    if (!names.contains(d.name())) names.add(d.name());
                    dev.merge(key, d.dev(), Boolean::logicalAnd);
                }
            }
        }
        List<Locked> out = new ArrayList<>();
        via.forEach((key, names) -> {
            int at = key.lastIndexOf('@');
            out.add(new Locked(key.substring(0, at), key.substring(at + 1), List.copyOf(names), dev.get(key)));
        });
        return out;
    }
}
