package org.remus.giteabot.ai;

import java.util.function.Supplier;

/**
 * Marks AI calls whose reply must be a single JSON object: the legacy tool protocol of the agents
 * and the critic's verdict. A client that can constrain its output (the OpenAI client with
 * structured output enabled on the integration) reads {@link #isActive()} and asks the provider
 * for JSON; every other client ignores the mark.
 *
 * <p>Set explicitly by the caller, never guessed from the prompt, and scoped to the calling
 * thread for the duration of {@link #expectJson}: the decorators ({@link RetryAiClient},
 * {@link LanguageInstructionAiClient}) call the provider client on the same thread. A call
 * outside the scope, such as a classic review, is always free text.</p>
 */
public final class JsonReplyScope {

    private static final ThreadLocal<Boolean> ACTIVE = new ThreadLocal<>();

    private JsonReplyScope() {
    }

    /** Runs {@code call} with JSON replies expected, restoring the previous state afterwards. */
    public static <T> T expectJson(Supplier<T> call) {
        Boolean previous = ACTIVE.get();
        ACTIVE.set(Boolean.TRUE);
        try {
            return call.get();
        } finally {
            if (previous == null) {
                ACTIVE.remove();
            } else {
                ACTIVE.set(previous);
            }
        }
    }

    /** Whether the current call expects a JSON object as its reply. */
    public static boolean isActive() {
        return Boolean.TRUE.equals(ACTIVE.get());
    }
}
