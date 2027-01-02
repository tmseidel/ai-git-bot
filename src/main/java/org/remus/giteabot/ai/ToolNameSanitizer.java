package org.remus.giteabot.ai;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Provider-agnostic helper for sanitising tool / function names that are
 * sent to LLM APIs.
 *
 * <p>Most provider tool-calling APIs validate function names against a
 * restricted alphabet (Anthropic and OpenAI accept {@code [a-zA-Z0-9_-]},
 * Google Gemini explicitly rejects names with more than one colon). The
 * project, however, exposes MCP tools system-wide as
 * {@code mcp:<server>:<tool>}, which fails those validators. The built-in
 * validation tool {@code g++} fails them too (Mistral rejects {@code +}).</p>
 *
 * <p>To keep behaviour consistent across providers and avoid surprise 400s
 * whenever a new MCP server is wired up, every native tool-calling client
 * funnels tool names through this helper:</p>
 * <ul>
 *   <li>{@link #sanitize(String)} is applied when <em>sending</em> a name
 *       to the provider — both for the tool declaration and when replaying
 *       prior assistant {@code tool_use}/{@code tool_call}/{@code functionCall}
 *       parts and their matching tool results.</li>
 *   <li>{@link #desanitize(String)} is applied when <em>reading</em> a name
 *       back from the provider, so the rest of the system continues to see
 *       the canonical MCP-style name (e.g. {@code mcp:github:issue_read}).</li>
 * </ul>
 *
 * <p>The mapping is a reversible substitution of {@code ":"} with
 * {@value #COLON_PLACEHOLDER} and of every other character outside
 * {@code [a-zA-Z0-9_-]} with {@code -uXXXX-}, its code point in hex (so
 * {@code "."} becomes {@code -u002E-}). The placeholders stay inside the
 * character class accepted by every provider and are highly unlikely to collide
 * with characters used in real tool names.</p>
 */
public final class ToolNameSanitizer {

    /** Placeholder substituted for {@code ':'} in provider-bound tool names. */
    public static final String COLON_PLACEHOLDER = "__";

    /** Characters that need a {@code -uXXXX-} placeholder once {@code ':'} is replaced. */
    private static final Pattern UNSAFE = Pattern.compile("[^a-zA-Z0-9_-]");

    /**
     * The placeholder has no underscore, so it cannot combine with a neighbour
     * into {@link #COLON_PLACEHOLDER}.
     */
    private static final Pattern ENCODED = Pattern.compile("-u(10[0-9A-F]{4}|[0-9A-F]{4,5})-");

    private ToolNameSanitizer() {
        // utility
    }

    /**
     * Convert a canonical tool name into a provider-safe form.
     * Returns {@code null} when the input is {@code null}.
     */
    public static String sanitize(String name) {
        return name == null ? null : UNSAFE.matcher(name.replace(":", COLON_PLACEHOLDER))
                .replaceAll(match -> String.format("-u%04X-", match.group().codePointAt(0)));
    }

    /**
     * Reverse a previously {@link #sanitize(String) sanitised} name.
     * Returns {@code null} when the input is {@code null}.
     */
    public static String desanitize(String name) {
        return name == null ? null : ENCODED.matcher(name.replace(COLON_PLACEHOLDER, ":"))
                .replaceAll(match -> Matcher.quoteReplacement(
                        Character.toString(Integer.parseInt(match.group(1), 16))));
    }
}

