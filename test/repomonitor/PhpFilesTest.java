package repomonitor;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static repomonitor.PythonFilesTest.names;
import static repomonitor.PythonFilesTest.unread;

class PhpFilesTest {

    @Test
    void readsRequireAndRequireDev() {
        Dependencies.Parsed p = PhpFiles.parse("""
                {"require": {"php": ">=8.2", "ext-json": "*", "lib-curl": "*", "composer-plugin-api": "^2",
                             "laravel/framework": "^11.0", "monolog/monolog": "^3"},
                 "require-dev": {"phpunit/phpunit": "^11"}}
                """);
        assertEquals("packagist", p.ecosystem());
        assertEquals(List.of("laravel/framework", "monolog/monolog", "phpunit/phpunit(dev)"), names(p));
        assertEquals("^11.0", p.deps().get(0).spec());
        assertEquals(List.of(), unread(p));
    }

    @Test
    void platformNamesAnyCase() {
        Dependencies.Parsed p = PhpFiles.parse("{\"require\": {\"PHP\": \"^8\", \"Ext-Json\": \"*\", \"php-64bit\": \"*\", \"a/b\": \"1\"}}");
        assertEquals(List.of("a/b"), names(p));
    }

    @Test
    void emptyArraysAndMissing() {
        for (String text : List.of("{\"require\": [], \"require-dev\": []}", "{}")) {
            Dependencies.Parsed p = PhpFiles.parse(text);
            assertEquals(List.of(), names(p));
            assertEquals(List.of(), unread(p));
        }
    }

    @Test
    void packagistTurnedOff() {
        for (String repos : List.of("[{\"packagist.org\": false}]", "{\"packagist.org\": false}")) {
            Dependencies.Parsed p = PhpFiles.parse("{\"repositories\": " + repos
                    + ", \"require\": {\"a/b\": \"1\"}, \"require-dev\": {\"c/d\": \"2\"}}");
            assertEquals(List.of(), names(p));
            assertEquals(List.of("a/b -> Packagist is turned off in composer.json",
                    "c/d -> Packagist is turned off in composer.json"), unread(p));
        }
    }
}
