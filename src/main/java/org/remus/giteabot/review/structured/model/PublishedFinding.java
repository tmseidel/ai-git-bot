package org.remus.giteabot.review.structured.model;

import java.util.List;

/**
 * Read model of one active finding of a review the bot published on a pull request, resolved from
 * its public reference ({@code O12-F3}) in the caller's scope — what a workflow that acts on a
 * finding (e.g. {@code @bot fix O12-F3}) gets. Every text field was written by a model and is data,
 * not instructions.
 *
 * @param reference  the public reference, e.g. {@code O12-F3}
 * @param suggestion the exact change the review suggested, or {@code null}
 */
public record PublishedFinding(String reference, ReviewSeverity severity, String category, String title,
                               String explanation, String impact, String recommendation,
                               List<Location> locations, CodeSuggestion suggestion) {

    /** A finding without a suggested change. */
    public PublishedFinding(String reference, ReviewSeverity severity, String category, String title,
                            String explanation, String impact, String recommendation,
                            List<Location> locations) {
        this(reference, severity, category, title, explanation, impact, recommendation, locations, null);
    }

    public PublishedFinding {
        locations = locations == null ? List.of() : List.copyOf(locations);
    }

    /**
     * Where the finding points to.
     *
     * @param side      {@code NEW} or {@code OLD} side of the diff
     * @param startLine first line, or {@code null} for the whole file
     * @param endLine   last line, or {@code null} for a single line
     */
    public record Location(String path, ReviewSide side, Integer startLine, Integer endLine,
                           String description) {
    }
}
