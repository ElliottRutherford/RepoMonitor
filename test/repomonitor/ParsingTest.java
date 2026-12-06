package repomonitor;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Repo names, owner targets, verdict words, bot detection and the JSON reader. */
class ParsingTest {

    @ParameterizedTest
    @CsvSource({
            "octocat/Hello-World, octocat/Hello-World",
            "https://github.com/octocat/Hello-World, octocat/Hello-World",
            "github.com/a/b.git, a/b",
            "https://github.com/a/b/, a/b",
            "my-org/*, my-org/*",
            "https://github.com/my-org, my-org/*",
            "github.com/my-org/, my-org/*",
    })
    void acceptedTargets(String input, String expected) {
        assertEquals(expected, GitHubClient.normalizeTarget(input));
    }

    @ParameterizedTest
    @ValueSource(strings = {"noslash", "a/b/c", "a/..", "../x", "a/b/*", "*/*", ""})
    void rejectedTargets(String input) {
        assertThrows(IllegalArgumentException.class, () -> GitHubClient.normalizeTarget(input));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "ABANDONED\\nwhy | ABANDONED",   // \\n stays literal here; the test turns it into a newline
            "**Verdict:** finished | FINISHED",
            "Slow moving project | SLOW-MOVING",
            "SLOW-MOVING | SLOW-MOVING",
            "Hmm, hard to say | (unclear)",
    })
    void verdictWords(String reply, String expected) {
        assertEquals(expected, ModelSummarizer.verdictOf(reply.replace("\\n", "\n")));
    }

    @Test
    void unauthorizedSaysWhichKeyOrThatThereWasNone() {
        assertTrue(ModelSummarizer.unauthorizedMessage("sk-ant-x", null).contains("entered in the app"));
        assertTrue(ModelSummarizer.unauthorizedMessage("", "sk-ant-x").contains("ANTHROPIC_API_KEY environment"));
        String none = ModelSummarizer.unauthorizedMessage("  ", "");
        assertTrue(none.startsWith("no Anthropic sign-in found"));
        assertFalse(none.contains("rejected"));
        assertTrue(ModelSummarizer.unauthorizedMessage(null, null).startsWith("no Anthropic sign-in found"));
    }

    @Test
    void botDetection() {
        assertTrue(GitHubClient.isBot(Map.of("login", "foo", "type", "Bot"), ""));
        assertTrue(GitHubClient.isBot(Map.of("login", "dependabot[bot]", "type", "User"), ""));
        assertTrue(GitHubClient.isBot(null, "github-actions"));
        assertFalse(GitHubClient.isBot(Map.of("login", "alice", "type", "User"), "Alice"));
        assertFalse(GitHubClient.isBot(Map.of("login", "botanist", "type", "User"), "Bo T"));
    }

    @Test
    void jsonRoundTrip() {
        Object o = Json.parse("{\"a\": [1, 2.5, true, null, \"x\\u00e9\\n\"], \"b\": {\"c\": \"d\"}}");
        assertEquals("d", Json.str(o, "b", "c"));
        assertEquals(1, Json.integer(o, "a", 0));
        assertTrue(Json.bool(o, "a", 2));
        assertNull(Json.at(o, "a", 3));
        assertEquals("xé\n", Json.str(o, "a", 4));
        assertEquals("", Json.str(o, "missing", "path"));
        String tricky = "quote \" backslash \\ tab \t newline \n control \u0001";
        assertEquals(tricky, Json.parse(Json.quote(tricky)));
        assertEquals(List.of(), Json.parse("[]"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "{", "[1,", "{\"a\" 1}", "OK", "{} trailing"})
    void badJsonIsRejected(String text) {
        assertThrows(IllegalArgumentException.class, () -> Json.parse(text));
    }
}
