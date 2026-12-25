package org.remus.giteabot.prworkflow.review;

import org.remus.giteabot.config.BotLanguages;
import org.remus.giteabot.util.TextSupport;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.List;

/**
 * Renders advisory MR task suggestions as one Markdown section of a review comment.
 *
 * <p>Server-provided text is untrusted: it is collapsed to a single line, Markdown syntax is
 * backslash-escaped and HTML-significant characters are entity-encoded so it cannot add links,
 * images, raw HTML or block structure.
 * Only suggestions with non-blank text fields and an absolute http(s) confirmation URL are shown.
 * An empty or invalid suggestion list produces no section at all.</p>
 */
public final class TaskSuggestionRenderer {

    private TaskSuggestionRenderer() {
    }

    /** The section, or {@code ""} when nothing valid should be shown. */
    public static String render(List<TaskSuggestion> suggestions, String language) {
        if (suggestions == null || suggestions.isEmpty()) {
            return "";
        }
        List<String> lines = new ArrayList<>();
        for (TaskSuggestion suggestion : suggestions) {
            if (!valid(suggestion)) {
                continue;
            }
            lines.add("- **" + escape(suggestion.title()) + "** — "
                    + escape(suggestion.projectName()) + ": " + escape(suggestion.evidence())
                    + " — [" + BotLanguages.text(language, "review.taskSuggestions.confirm") + "]("
                    + safeUrl(suggestion.confirmUrl()) + ")");
        }
        if (lines.isEmpty()) {
            return "";
        }
        return "### " + BotLanguages.text(language, "review.taskSuggestions.title") + "\n\n"
                + String.join("\n", lines);
    }

    private static boolean valid(TaskSuggestion suggestion) {
        return suggestion != null
                && notBlank(suggestion.title())
                && notBlank(suggestion.projectName())
                && notBlank(suggestion.evidence())
                && isHttpUrl(suggestion.confirmUrl());
    }

    private static boolean notBlank(String value) {
        return value != null && !value.isBlank();
    }

    static boolean isHttpUrl(String value) {
        if (value == null || value.isBlank()) {
            return false;
        }
        String candidate = value.strip();
        if (candidate.chars().anyMatch(c -> Character.isWhitespace(c) || Character.isISOControl(c))) {
            return false;
        }
        try {
            URI uri = new URI(candidate);
            String scheme = uri.getScheme();
            if (scheme == null || !(scheme.equalsIgnoreCase("http") || scheme.equalsIgnoreCase("https"))) {
                return false;
            }
            return uri.getHost() != null && !uri.getHost().isBlank();
        } catch (URISyntaxException e) {
            return false;
        }
    }

    /** Collapse the value to one line and escape Markdown/HTML syntax so it stays literal text. */
    static String escape(String value) {
        String singleLine = TextSupport.collapseWhitespace(value);
        StringBuilder out = new StringBuilder(singleLine.length());
        for (int i = 0; i < singleLine.length(); i++) {
            char c = singleLine.charAt(i);
            switch (c) {
                case '\\' -> out.append("\\\\");
                case '&' -> out.append("&amp;");
                case '<' -> out.append("&lt;");
                case '>' -> out.append("&gt;");
                case '`', '*', '_', '[', ']', '~' -> out.append('\\').append(c);
                default -> out.append(c);
            }
        }
        return out.toString();
    }

    /** Keep the validated URL inside a Markdown destination; parentheses are percent-encoded. */
    private static String safeUrl(String value) {
        return value.strip().replace("(", "%28").replace(")", "%29");
    }
}
