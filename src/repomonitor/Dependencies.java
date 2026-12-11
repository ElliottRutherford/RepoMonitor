package repomonitor;

import java.io.IOException;
import java.nio.charset.MalformedInputException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.function.IntConsumer;

/** A project's dependencies, read from its build file, and the GitHub repositories behind them. */
final class Dependencies {

    private Dependencies() {}

    /** One direct dependency. spec is the version as written, e.g. "^4.18.0" or "github:o/r". */
    record Dependency(String name, String spec, boolean dev) {}

    /** A dependency with no GitHub repository to check, and why. */
    record Unmapped(Dependency dependency, String reason) {}

    /** repos: GitHub repo to the dependencies that come from it, in file order. */
    /**
     * Which repo each dependency belongs to, the ones that have none, each package's warnings (deprecation and known
     * vulnerabilities) and, when the vulnerability check could not be done, a note saying why (else null).
     */
    record Mapping(Map<String, List<Dependency>> repos, List<Unmapped> unmapped,
                   Map<Dependency, List<String>> warnings, String vulnerabilityNote,
                   LockFiles.Lock lock, List<Vulnerable> transitive) {
        Mapping(Map<String, List<Dependency>> repos, List<Unmapped> unmapped) {
            this(repos, unmapped, Map.of(), null);
        }

        Mapping(Map<String, List<Dependency>> repos, List<Unmapped> unmapped,
                Map<Dependency, List<String>> warnings, String vulnerabilityNote) {
            this(repos, unmapped, warnings, vulnerabilityNote, null, List.of());
        }

        List<String> warnings(Dependency d) {
            return warnings.getOrDefault(d, List.of());
        }

        /** The warnings of a repo's packages: "w; w", or "name: w; w | name: w" when the repo has several packages. */
        /** One entry per warning of the repo's dependencies, "name: " first when the repo has several. */
        List<String> warningLines(String repo) {
            List<Dependency> deps = repos.getOrDefault(repo, List.of());
            List<String> lines = new ArrayList<>();
            for (Dependency d : deps) {
                for (String w : warnings(d)) lines.add(deps.size() > 1 ? d.name() + ": " + w : w);
            }
            return lines;
        }

        String warningsFor(String repo) {
            List<Dependency> deps = repos.getOrDefault(repo, List.of());
            List<String> parts = new ArrayList<>();
            for (Dependency d : deps) {
                if (warnings(d).isEmpty()) continue;
                String joined = String.join("; ", warnings(d));
                parts.add(deps.size() > 1 ? d.name() + ": " + joined : joined);
            }
            return String.join(" | ", parts);
        }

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

    /** A package the dependencies pull in that has known vulnerabilities (ids), most first. */
    /** warningsFor() text stored in history, back as lines: split only between dependencies, never inside a warning. */
    static List<String> warningLines(String joined) {
        return joined.isEmpty() ? List.of() : List.of(joined.split(" \\| "));
    }

    record Vulnerable(LockFiles.Locked pkg, List<String> ids) {}

    /** Where one dependency lives: repo ("owner/name") or, if none, the reason. */
    /** A lookup's answer: the repo or why there's none, plus the newest version and any deprecation note (null if unknown). */
    record Resolution(String repo, String reason, String latest, String deprecated) {
        static Resolution repo(String repo) { return new Resolution(repo, null, null, null); }
        static Resolution none(String reason) { return new Resolution(null, reason, null, null); }

        Resolution with(String latest, String deprecated) {
            return new Resolution(repo, reason, latest == null || latest.isBlank() ? null : latest.strip(),
                    deprecated == null || deprecated.isBlank() ? null : deprecated.strip());
        }
    }

    /** What a build file lists. ecosystem: "npm" or "maven". unread: entries that could not be read at all. */
    record Parsed(String ecosystem, List<Dependency> deps, List<Unmapped> unread, LockFiles.Lock lock) {
        Parsed(String ecosystem, List<Dependency> deps, List<Unmapped> unread) {
            this(ecosystem, deps, unread, null);
        }
    }

    /** The registry could not be asked (outage, timeout), as opposed to answering "not found" or "not on GitHub". */
    static boolean lookupFailed(Unmapped u) {
        // shortcut: every lookup error reason contains "error: " (npm, PyPI, Maven Central, map()); a flag on Resolution if that changes
        return u.reason().contains("error: ");
    }

    /** The form two names are compared in: Python's normalized name, a crate with _ as -, otherwise lower case. */
    static String key(String ecosystem, String name) {
        if (ecosystem.equals("pypi")) return PythonFiles.normalize(name);
        if (ecosystem.equals("cargo")) return name.toLowerCase(Locale.ROOT).replace('_', '-');   // crates.io: one name
        return name.toLowerCase(Locale.ROOT);
    }

    /** Names in current (read or not) that baseline doesn't have: what a change adds. */
    static Set<String> newNames(Parsed current, Parsed baseline) {
        Set<String> before = new HashSet<>();
        for (Dependency d : baseline.deps()) before.add(key(baseline.ecosystem(), d.name()));
        for (Unmapped u : baseline.unread()) before.add(key(baseline.ecosystem(), u.dependency().name()));
        Set<String> added = new LinkedHashSet<>();
        for (Dependency d : current.deps()) {
            if (!before.contains(key(current.ecosystem(), d.name()))) added.add(d.name());
        }
        for (Unmapped u : current.unread()) {
            if (!before.contains(key(current.ecosystem(), u.dependency().name()))) added.add(u.dependency().name());
        }
        return added;
    }

    /** "packages" for npm, "dependencies" for Maven (singular when count is 1). */
    static String noun(String ecosystem, int count) {
        if (ecosystem.equals("npm") || ecosystem.equals("pypi") || ecosystem.equals("packagist") || ecosystem.equals("nuget")
                || ecosystem.equals("pub")) return count == 1 ? "package" : "packages";
        if (ecosystem.equals("go")) return count == 1 ? "module" : "modules";
        if (ecosystem.equals("cargo")) return count == 1 ? "crate" : "crates";
        if (ecosystem.equals("rubygems")) return count == 1 ? "gem" : "gems";
        return count == 1 ? "dependency" : "dependencies";
    }

    private static final int PARALLEL = 8;

    /**
     * Resolves every dependency, several at a time. unread entries come first in the result's unmapped list,
     * then failed lookups in file order. One failed lookup never affects the others.
     */
    static Mapping map(List<Dependency> deps, List<Unmapped> unread, Function<Dependency, Resolution> resolve)
            throws InterruptedException {
        return map(deps, unread, resolve, done -> {});
    }

    /** As map(), and calls progress with the number of lookups finished so far (from the lookup threads). */
    static Mapping map(List<Dependency> deps, List<Unmapped> unread, Function<Dependency, Resolution> resolve,
                       IntConsumer progress) throws InterruptedException {
        return map(deps, unread, resolve, progress, new LinkedHashMap<>());
    }

    /** As map(), and puts each dependency's lookup result in facts. */
    static Mapping map(List<Dependency> deps, List<Unmapped> unread, Function<Dependency, Resolution> resolve,
                       IntConsumer progress, Map<Dependency, Resolution> facts) throws InterruptedException {
        ExecutorService pool = Executors.newFixedThreadPool(PARALLEL);
        AtomicInteger finished = new AtomicInteger();
        try {
            List<Callable<Resolution>> jobs = new ArrayList<>();
            for (Dependency d : deps) {
                jobs.add(() -> {
                    try {
                        return resolve.apply(d);
                    } finally {
                        progress.accept(finished.incrementAndGet());
                    }
                });
            }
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
                facts.put(deps.get(i), r);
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
        boolean requirements = name.contains("requirements") && name.endsWith(".txt");
        boolean dotnetProject = name.endsWith(".csproj") || name.endsWith(".fsproj") || name.endsWith(".vbproj");
        if (!requirements && !dotnetProject && !List.of("package.json", "pyproject.toml", "pipfile", "pom.xml", "build.gradle", "build.gradle.kts",
                "libs.versions.toml", "go.mod", "cargo.toml", "gemfile", "composer.json", "packages.config", "pubspec.yaml").contains(name)) {
            throw new IllegalArgumentException("Not a supported build file (use package.json, requirements.txt, "
                    + "pyproject.toml, Pipfile, pom.xml, build.gradle(.kts), libs.versions.toml, go.mod, Cargo.toml, Gemfile, composer.json, *.csproj, packages.config or pubspec.yaml)");
        }
        String text;
        try {
            text = Files.readString(file, StandardCharsets.UTF_8).replaceFirst("^\uFEFF", "");   // PowerShell 5.1 writes a BOM
        } catch (MalformedInputException e) {
            throw new IllegalArgumentException("Not a valid " + name + ": it isn't UTF-8 text (save it as UTF-8)");
        }
        if (requirements) return PythonFiles.requirements(text, name.contains("dev") || name.contains("test"));
        if (dotnetProject) return DotNetFiles.project(text, centralNear(file));
        Parsed parsed = switch (name) {
            case "package.json" -> new Parsed("npm", NpmRegistry.parse(text), List.of());
            case "pyproject.toml" -> PythonFiles.pyproject(text);
            case "pipfile" -> PythonFiles.pipfile(text);
            case "pom.xml" -> JavaBuildFiles.pom(text);
            case "libs.versions.toml" -> JavaBuildFiles.catalogFile(text);
            case "go.mod" -> GoModules.parse(text);
            case "cargo.toml" -> CargoFiles.parse(text);
            case "gemfile" -> RubyFiles.parse(text);
            case "composer.json" -> PhpFiles.parse(text);
            case "packages.config" -> DotNetFiles.packagesConfig(text);
            case "pubspec.yaml" -> DartFiles.parse(text);
            case "build.gradle", "build.gradle.kts" -> JavaBuildFiles.gradle(text, catalogNear(file));
            default -> throw new IllegalStateException("unreachable: " + name);
        };
        return new Parsed(parsed.ecosystem(), parsed.deps(), parsed.unread(), LockFiles.near(file, parsed));
    }

    /** Directory.Packages.props (central package versions) in the project's folder or up to 3 folders above. */
    private static DotNetFiles.Central centralNear(Path project) throws IOException {
        Path dir = project.toAbsolutePath().getParent();
        for (int up = 0; up <= 3 && dir != null; up++, dir = dir.getParent()) {
            Path props = dir.resolve("Directory.Packages.props");
            if (!Files.isRegularFile(props)) continue;
            try {
                return DotNetFiles.central(Files.readString(props, StandardCharsets.UTF_8).replaceFirst("^\uFEFF", ""));
            } catch (MalformedInputException e) {
                throw new IllegalArgumentException("Not a valid Directory.Packages.props: it isn't UTF-8 text (save it as UTF-8)");
            }
        }
        return DotNetFiles.Central.NONE;
    }

    /** The version catalog (gradle/libs.versions.toml) in the build file's folder or up to 3 folders above. */
    private static Map<String, String> catalogNear(Path buildFile) throws IOException {
        Path dir = buildFile.toAbsolutePath().getParent();
        for (int up = 0; up <= 3 && dir != null; up++, dir = dir.getParent()) {
            Path toml = dir.resolve("gradle").resolve("libs.versions.toml");
            if (!Files.isRegularFile(toml)) continue;
            try {
                return JavaBuildFiles.catalog(Files.readString(toml, StandardCharsets.UTF_8));
            } catch (MalformedInputException e) {
                throw new IllegalArgumentException("Not a valid libs.versions.toml: it isn't UTF-8 text (save it as UTF-8)");
            }
        }
        return Map.of();
    }

    /** Finds the GitHub repository of everything read: npm on the npm registry, the rest on Maven Central. */
    static Mapping lookUp(Parsed p) throws InterruptedException {
        return lookUp(p, done -> {});
    }

    /** As lookUp(), reporting progress like map(). */
    static Mapping lookUp(Parsed p, IntConsumer progress) throws InterruptedException {
        Function<Dependency, Resolution> resolve = switch (p.ecosystem()) {
            case "npm" -> new NpmRegistry()::resolve;
            case "pypi" -> new PyPI()::resolve;
            case "go" -> new GoModules()::resolve;
            case "cargo" -> new CratesIo()::resolve;
            case "rubygems" -> new RubyGems()::resolve;
            case "packagist" -> new Packagist()::resolve;
            case "nuget" -> new NuGet()::resolve;
            case "pub" -> new PubDev()::resolve;
            default -> new MavenCentral()::resolve;
        };
        Map<Dependency, Resolution> facts = new LinkedHashMap<>();
        Mapping m = map(p.deps(), p.unread(), resolve, progress, facts);
        return Vulnerabilities.annotate(p.ecosystem(), m, facts, p.lock(), new Vulnerabilities());
    }
}
