package org.remus.giteabot.workflowrun.model;

/**
 * The estimated output speed of the AI provider: output tokens ÷ provider request time.
 *
 * <p>The clients do not stream (or, for Ollama and llama.cpp, do not record when the first chunk
 * arrived), so the request time is the whole request: it includes the network round trip, the
 * provider's queueing and the prompt processing before the first output token. The estimate is
 * therefore lower than the provider's actual generation speed, most so for short responses to long
 * prompts.</p>
 */
public final class OutputSpeed {

    private OutputSpeed() {
        // utility class
    }

    /**
     * Output tokens per second, or {@code null} when nothing meaningful can be said: no output tokens
     * or no measured request time.
     */
    public static Double tokensPerSecond(long outputTokens, long modelTimeMs) {
        if (outputTokens <= 0 || modelTimeMs <= 0) {
            return null;
        }
        return outputTokens * 1000.0 / modelTimeMs;
    }
}
