package repomonitor;

import java.io.IOException;
import java.nio.charset.MalformedInputException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Function;

/** A project's dependencies, read from its build file, and the GitHub repositories behind them. */
final class Dependencies {

    private Dependencies() {}

    /** One direct dependency. spec is the version as written, e.g. "^4.18.0" or "github:o/r". */
    record Dependency(String name, String spec, boolean dev) {}

    /** A dependency with no GitHub repository to check, and why. */
    record Unmapped(Dependency dependency, String reason) {}

    /** repos: GitHub repo to the dependencies that come from it, in file order. */
    record Mapping(Map<String, List<Dependency>> repos, List<Unmapped> unmapped) {
        int packageCount() {
            return repos.values().stream().mapToInt(List::size).sum() + unmapped.size();
        }

        /** "express", or "@babel/core, @babel/parser (dev)" when every dependency of the repo is dev/test only. */
        String label(String repo) {
            List<Dependency> deps = repos.get(repo);
            if (deps == null) return "";
            String names = String.join(", ", deps.stream().map(Dependency::name).toList());
            return deps.stream().allMatch(Dependency::dev) ? names + " (dev)" : names;
        }
    }

    /** Where one dependency lives: repo ("owner/name") or, if none, the reason. */
    record Resolution(String repo, String reason) {
        static Resolution repo(String repo) { return new Resolution(repo, null); }
        static Resolution none(String reason) { return new Resolution(null, reason); }
    }

    /** What a build file lists. ecosystem: "npm" or "maven". unread: entries that could not be read at all. */
    record Parsed(String ecosystem, List<Dependency> deps, List<Unmapped> unread) {}

    private static final int PARALLEL = 8;

    /**
     * Resolves every dependency, several at a time. unread entries come first in the result's unmapped list,
     * then failed lookups in file order. One failed lookup never affects the others.
     */
    static Mapping map(List<Dependency> deps, List<Unmapped> unread, Function<Dependency, Resolution> resolve)
            throws InterruptedException {
        ExecutorService pool = Executors.newFixedThreadPool(PARALLEL);
        try {
            List<Callable<Resolution>> jobs = new ArrayList<>();
            for (Dependency d : deps) jobs.add(() -> resolve.apply(d));
            List<Future<Resolution>> done = pool.invokeAll(jobs);
            Map<String, List<Dependency>> repos = new LinkedHashMap<>();
            List<Unmapped> unmapped = new ArrayList<>(unread);
            for (int i = 0; i < deps.size(); i++) {
                Resolution r;
                try {
                    r = done.get(i).get();
                } catch (ExecutionException e) {
                    r = Resolution.none("lookup error: " + e.getCause().getMessage());
                }
                if (r.repo() != null) repos.computeIfAbsent(r.repo(), k -> new ArrayList<>()).add(deps.get(i));
                else unmapped.add(new Unmapped(deps.get(i), r.reason()));
            }
            return new Mapping(repos, unmapped);
        } finally {
            pool.shutdownNow();
        }
    }

    /** Reads a supported build file, chosen by its name. Throws IllegalArgumentException for anything else. */
    static Parsed read(Path file) throws IOException {
        String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
        if (!List.of("package.json").contains(name)) {
            throw new IllegalArgumentException(
                    "Not a supported build file (use package.json, pom.xml, build.gradle(.kts) or libs.versions.toml)");
        }
        String text;
        try {
            text = Files.readString(file, StandardCharsets.UTF_8);
        } catch (MalformedInputException e) {
            throw new IllegalArgumentException("Not a valid " + name + ": it isn't UTF-8 text (save it as UTF-8)");
        }
        return switch (name) {
            case "package.json" -> new Parsed("npm", NpmRegistry.parse(text), List.of());
            default -> throw new IllegalStateException("unreachable: " + name);
        };
    }

    /** Finds the GitHub repository of everything read. */
    static Mapping lookUp(Parsed p) throws InterruptedException {
        return map(p.deps(), p.unread(), new NpmRegistry()::resolve);
    }
}
