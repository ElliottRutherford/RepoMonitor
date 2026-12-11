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
                return notYet(dir, name, "yarn.lock", "pnpm-lock.yaml");
            }
            default -> {
                return null;
            }
        }
    }

    private interface Reader {
        Lock read(String text);
    }

    private static Lock read(Path lock, String manifest, Reader reader) throws IOException {
        String file = lock.getFileName().toString();
        try {
            Lock l = reader.read(Files.readString(lock, StandardCharsets.UTF_8).replaceFirst("^﻿", ""));
            return l;
        } catch (MalformedInputException e) {
            return Lock.problem(file, couldNot(file, "it isn't UTF-8 text", manifest));
        } catch (RuntimeException e) {
            return Lock.problem(file, couldNot(file, why(e), manifest));
        }
    }

    private static Lock notYet(Path dir, String manifest, String... files) {
        for (String f : files) {
            if (Files.isRegularFile(dir.resolve(f))) return Lock.problem(f, f + " isn't read yet; versions from " + manifest);
        }
        return null;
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
            nodes.put(key, new Node(key.substring(key.lastIndexOf("node_modules/") + "node_modules/".length()),
                    Json.str(v, "version"), deps));
        });
        Map<String, String> ids = new LinkedHashMap<>();
        Map<String, String> versions = new LinkedHashMap<>();
        for (Dependencies.Dependency d : direct) {
            String id = "node_modules/" + d.name();
            if (nodes.containsKey(id)) {
                ids.put(d.name(), id);
                versions.put(d.name(), nodes.get(id).version());
            }
        }
        return new Lock(file, versions, reachable(nodes, direct, ids), null);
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

    // ---------- the graph ----------

    /**
     * Every package reachable from the direct dependencies (directIds: manifest name to node id), except the direct
     * nodes themselves, in the order first found. dev: reached only from dev dependencies.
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
                    if (directNodes.contains(next)) continue;
                    List<String> names = via.computeIfAbsent(next, k -> new ArrayList<>());
                    if (!names.contains(d.name())) names.add(d.name());
                    dev.merge(next, d.dev(), Boolean::logicalAnd);
                }
            }
        }
        List<Locked> out = new ArrayList<>();
        via.forEach((id, names) -> out.add(new Locked(nodes.get(id).name(), nodes.get(id).version(), List.copyOf(names), dev.get(id))));
        return out;
    }
}
