package org.remus.giteabot.review.structured.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.remus.giteabot.review.structured.model.CodeSuggestion;

/** The optional suggested change of a finding; see {@link CodeSuggestion}. */
@Data
@NoArgsConstructor
@Embeddable
public class ReviewFindingSuggestion {

    @Column(name = "suggestion_path", length = 1024)
    private String path;

    @Column(name = "suggestion_start_line")
    private Integer startLine;

    @Column(name = "suggestion_end_line")
    private Integer endLine;

    @Column(name = "suggestion_original", columnDefinition = "TEXT")
    private String original;

    @Column(name = "suggestion_replacement", columnDefinition = "TEXT")
    private String replacement;

    /** {@code null} for {@code null}: a finding without a suggestion has none of the columns set. */
    public static ReviewFindingSuggestion of(CodeSuggestion suggestion) {
        if (suggestion == null) {
            return null;
        }
        ReviewFindingSuggestion stored = new ReviewFindingSuggestion();
        stored.path = suggestion.path();
        stored.startLine = suggestion.startLine();
        stored.endLine = suggestion.endLine();
        stored.original = suggestion.original();
        stored.replacement = suggestion.replacement();
        return stored;
    }

    public CodeSuggestion toModel() {
        return new CodeSuggestion(path, startLine, endLine, original, replacement);
    }
}
