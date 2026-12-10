package repomonitor;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import repomonitor.Dependencies.Dependency;
import repomonitor.Dependencies.Parsed;
import repomonitor.Dependencies.Unmapped;

/** Reads the packages a composer.json requires. */
final class PhpFiles {

    static final String PACKAGIST_OFF = "Packagist is turned off in composer.json";

    /** Platform entries: PHP itself and Composer, not packages. ext-* and lib-* are checked by prefix. */
    private static final Set<String> PLATFORM = Set.of("php", "php-64bit", "php-ipv6", "php-zts", "php-debug", "hhvm",
            "composer", "composer-plugin-api", "composer-runtime-api");

    private PhpFiles() {}

    static Parsed parse(String text) {
        Object root;
        try {
            root = Json.parse(text);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("Not a valid composer.json: " + e.getMessage());
        }
        if (!(root instanceof Map<?, ?>)) {
            throw new IllegalArgumentException("Not a valid composer.json: it should be a JSON object");
        }
        boolean off = packagistOff(Json.at(root, "repositories"));
        List<Dependency> deps = new ArrayList<>();
        List<Unmapped> unread = new ArrayList<>();
        for (String section : List.of("require", "require-dev")) {
            if (!(Json.at(root, section) instanceof Map<?, ?> entries)) continue;   // [] is PHP's empty map
            for (Map.Entry<?, ?> e : entries.entrySet()) {
                String name = String.valueOf(e.getKey());
                String lower = name.toLowerCase(Locale.ROOT);
                if (PLATFORM.contains(lower) || lower.startsWith("ext-") || lower.startsWith("lib-")) continue;
                Dependency d = new Dependency(name, e.getValue() instanceof String s ? s : "", section.equals("require-dev"));
                if (off) unread.add(new Unmapped(d, PACKAGIST_OFF));
                else deps.add(d);
            }
        }
        return new Parsed("packagist", deps, unread);
    }

    /** True when repositories holds "packagist.org": false, in the object or the list form. */
    private static boolean packagistOff(Object repositories) {
        if (repositories instanceof Map<?, ?> m) return Boolean.FALSE.equals(m.get("packagist.org"));
        if (repositories instanceof List<?> l) {
            return l.stream().anyMatch(r -> r instanceof Map<?, ?> m && Boolean.FALSE.equals(m.get("packagist.org")));
        }
        return false;
    }
}
