package org.remus.giteabot.review.structured.model;

import java.util.List;

/**
 * Model-supplied content of one finding. {@code clientKey} is the draft-local upsert key;
 * the server assigns the identity ({@code O1234-F<ordinal>}) the model can never choose.
 *
 * @param suggestion the change that fixes the finding, already located in the diff, or {@code null}
 */
public record FindingDraft(
        String clientKey,
        ReviewSeverity severity,
        String category,
        String title,
        String explanation,
        String impact,
        String recommendation,
        List<LocationDraft> locations,
        CodeSuggestion suggestion) {

    /** A finding without a suggested change. */
    public FindingDraft(String clientKey, ReviewSeverity severity, String category, String title,
                        String explanation, String impact, String recommendation,
                        List<LocationDraft> locations) {
        this(clientKey, severity, category, title, explanation, impact, recommendation, locations, null);
    }
}
