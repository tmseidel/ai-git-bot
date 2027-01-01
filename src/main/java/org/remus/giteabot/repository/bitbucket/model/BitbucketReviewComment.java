package org.remus.giteabot.repository.bitbucket.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Data;
import org.remus.giteabot.repository.model.CommentId;
import org.remus.giteabot.repository.model.ReviewComment;

import java.util.List;

/**
 * Bitbucket Cloud implementation of {@link ReviewComment}.
 * API response model for a Bitbucket pull request comment.
 * Returned by GET /repositories/{workspace}/{repo}/pullrequests/{pr_id}/comments
 */
@Data
@JsonIgnoreProperties(ignoreUnknown = true)
public class BitbucketReviewComment implements ReviewComment {

    private CommentId.NumericCommentId id;

    @JsonProperty("content")
    private BitbucketContent content;

    private String path;

    @JsonProperty("diff_hunk")
    private String diffHunk;

    private Integer line;

    private BitbucketReview.BitbucketUser user;

    /** The place in the diff; {@code null} for a comment on the pull request itself. */
    private BitbucketInline inline;

    /** The comment this one replies to; {@code null} for the first comment of a thread. */
    private Parent parent;

    /** Set once the thread is resolved. */
    private Resolution resolution;

    private boolean deleted;

    /** Whether this is the first comment of an unresolved thread on a file or its lines. */
    public boolean isOpenInlineThread() {
        return inline != null && parent == null && resolution == null && !deleted;
    }

    @Override
    public String getBody() {
        return content != null ? content.getRaw() : null;
    }

    @Override
    public String getUserId() {
        return user != null ? user.getAccountId() : null;
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Parent(Long id) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Resolution(String type) {
    }

    /** @param next address of the next page, {@code null} on the last one */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Page(List<BitbucketReviewComment> values, String next) {
    }
}
