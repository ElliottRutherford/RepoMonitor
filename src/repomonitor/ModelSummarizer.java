package repomonitor;

import com.anthropic.client.AnthropicClient;
import com.anthropic.client.okhttp.AnthropicOkHttpClient;
import com.anthropic.errors.AnthropicException;
import com.anthropic.errors.AnthropicIoException;
import com.anthropic.errors.AnthropicServiceException;
import com.anthropic.errors.CredentialResolutionException;
import com.anthropic.errors.NoCredentialsException;
import com.anthropic.errors.OverloadedException;
import com.anthropic.errors.PermissionDeniedException;
import com.anthropic.errors.RateLimitException;
import com.anthropic.errors.UnauthorizedException;
import com.anthropic.models.beta.AnthropicBeta;
import com.anthropic.models.beta.messages.BetaFallbacksParam;
import com.anthropic.models.beta.messages.BetaMessage;
import com.anthropic.models.beta.messages.BetaOutputConfig;
import com.anthropic.models.beta.messages.BetaStopReason;
import com.anthropic.models.beta.messages.MessageCreateParams;

import java.io.IOException;
import java.util.Locale;
import java.util.stream.Collectors;

/**
 * Asks Claude (through the official Anthropic Java SDK) whether a stale repo looks ABANDONED,
 * FINISHED, or SLOW-MOVING, with a short explanation.
 *
 * Credentials: an API key passed in, otherwise whatever the SDK finds on its own: the
 * ANTHROPIC_API_KEY environment variable or a sign-in made with `ant auth login`.
 */
public class ModelSummarizer implements AutoCloseable {

    static final String MODEL = "claude-opus-5-5";

    private static final String SYSTEM_PROMPT = """
            You assess the health of GitHub repositories. You are given activity data for one repository.
            Reply in this format:
            Line 1: exactly one verdict word: ABANDONED, FINISHED, or SLOW-MOVING.
            Then 2-3 plain-English sentences explaining why.
            Guidance: judge upkeep by people. Commits by bots (Dependabot, Renovate, CI) are automated and do
            not show anyone is maintaining the project. A project with no recent commits, releases, merged PRs
            or maintainer comments, and open issues piling up without replies, looks ABANDONED. A project that
            is quiet but has few or no open issues, or is archived on purpose, may be FINISHED. A project with
            sparse but ongoing human commits, releases, merges or maintainer replies is SLOW-MOVING.
            If active forks are listed, name the most promising one in your explanation as a place where
            work continues (a fork does not change the verdict on the original repository).
            Use only the data provided and say so if the evidence is thin.
            """;

    private final String apiKey;
    private AnthropicClient client;   // created on first use, so a missing key surfaces as a per-repo message

    /** apiKey may be null or blank to let the SDK find credentials itself. */
    public ModelSummarizer(String apiKey) {
        this.apiKey = apiKey == null ? "" : apiKey.strip();
    }

    private synchronized AnthropicClient client() {
        if (client == null) {
            client = apiKey.isEmpty()
                    ? AnthropicOkHttpClient.fromEnv()
                    : AnthropicOkHttpClient.builder().apiKey(apiKey).build();
        }
        return client;
    }

    /**
     * Anthropic answers 401 both for a bad key and for a request with no key at all (the SDK sends one
     * without credentials when it finds none). Say which of the two it was, naming where the key came from.
     */
    static String unauthorizedMessage(String appKey, String envKey) {
        if (appKey != null && !appKey.isBlank()) {
            return "Anthropic rejected the API key entered in the app (expired, revoked, or mistyped)";
        }
        if (envKey != null && !envKey.isBlank()) {
            return "Anthropic rejected the key in the ANTHROPIC_API_KEY environment variable "
                    + "(expired, revoked, or mistyped)";
        }
        return "no Anthropic sign-in found: paste an API key into the app, set ANTHROPIC_API_KEY, "
                + "or run `ant auth login` (if you already did, the sign-in may have expired: run it again)";
    }

    /**
     * A problem with the Anthropic sign-in or account (no credentials, rejected key, no access to the
     * model, no credit). Every other request in the run would fail the same way, so callers stop asking.
     */
    public static final class AccountException extends IOException {
        private static final long serialVersionUID = 1L;

        AccountException(String message) {
            super(message);
        }
    }

    public String summarize(RepoHealth h) throws IOException, InterruptedException {
        MessageCreateParams params = MessageCreateParams.builder()
                .model(MODEL)
                .maxTokens(16000L)   // a cap, not a target: thinking counts toward it, the reply itself is short
                .system(SYSTEM_PROMPT)
                .addUserMessage(h.toReport())
                // A short judgement call: low effort keeps it quick and cheap without hurting the verdict.
                .outputConfig(BetaOutputConfig.builder().effort(BetaOutputConfig.Effort.LOW).build())
                // If a safety classifier declines the request, the server retries it on a suitable model.
                .addBeta(AnthropicBeta.SERVER_SIDE_FALLBACK_2026_07_01)
                .fallbacks(BetaFallbacksParam.ofDefault())
                .build();

        BetaMessage reply;
        try {
            reply = client().beta().messages().create(params);   // the SDK retries 429/5xx twice by itself
        } catch (NoCredentialsException | CredentialResolutionException e) {
            throw new AccountException(unauthorizedMessage(apiKey, System.getenv("ANTHROPIC_API_KEY")));
        } catch (UnauthorizedException e) {
            throw new AccountException(unauthorizedMessage(apiKey, System.getenv("ANTHROPIC_API_KEY")));
        } catch (PermissionDeniedException e) {
            throw new AccountException("this Anthropic key is not allowed to use " + MODEL);
        } catch (RateLimitException e) {
            throw new IOException("Claude rate limit reached; try again in a little while");
        } catch (OverloadedException e) {
            throw new IOException("Claude is overloaded right now; try again shortly");
        } catch (AnthropicServiceException e) {
            if (String.valueOf(e.getMessage()).toLowerCase(Locale.ROOT).contains("credit balance")) {
                throw new AccountException("the Anthropic account is out of credit; add credit in the Claude Console");
            }
            throw new IOException("Claude API error: " + shorten(e.getMessage()));
        } catch (AnthropicIoException e) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException("cancelled");
            throw new IOException("could not reach the Claude API: " + shorten(e.getMessage()));
        } catch (AnthropicException e) {
            throw new IOException("Claude request failed: " + shorten(e.getMessage()));
        }
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException("cancelled");

        if (reply.stopReason().map(BetaStopReason.REFUSAL::equals).orElse(false)) {
            throw new IOException("Claude declined to assess this repository");
        }
        String text = reply.content().stream()
                .flatMap(block -> block.text().stream())
                .map(t -> t.text())
                .collect(Collectors.joining("\n"))
                .strip();
        if (text.isEmpty()) throw new IOException("Claude returned an empty reply");
        return text;
    }

    /**
     * Pulls the verdict word out of a reply's first line, tolerating extras such as
     * "**Verdict:** abandoned". Returns "(unclear)" if none of the three words is there.
     */
    public static String verdictOf(String reply) {
        String first = reply.lines().findFirst().orElse("").toUpperCase(Locale.ROOT);
        if (first.contains("ABANDONED")) return "ABANDONED";
        if (first.contains("FINISHED")) return "FINISHED";
        if (first.contains("SLOW-MOVING") || first.contains("SLOW MOVING")) return "SLOW-MOVING";
        return "(unclear)";
    }

    private static String shorten(String s) {
        if (s == null) return "";
        s = s.strip();
        return s.length() > 200 ? s.substring(0, 200) + "..." : s;
    }

    @Override
    public synchronized void close() {
        if (client != null) client.close();
    }
}
