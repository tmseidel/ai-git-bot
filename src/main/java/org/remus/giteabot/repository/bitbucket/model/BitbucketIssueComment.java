package org.remus.giteabot.repository.bitbucket.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Data;
import org.remus.giteabot.repository.model.IssueComment;

import java.util.List;

/**
 * API response model for a Bitbucket Cloud issue comment.
 * Returned (paginated, see {@link Page}) by
 * GET /repositories/{workspace}/{repo}/issues/{issue_id}/comments
 */
@Data
@JsonIgnoreProperties(ignoreUnknown = true)
public class BitbucketIssueComment {

    private BitbucketContent content;
    @JsonProperty("created_on")
    private String createdOn;
    private BitbucketAccount user;

    public IssueComment toIssueComment() {
        return new IssueComment(user != null ? user.toIssueAuthor() : null, content != null ? content.text() : null,
                IssueComment.parseTimestamp(createdOn));
    }

    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class Page {
        private List<BitbucketIssueComment> values;
    }
}
