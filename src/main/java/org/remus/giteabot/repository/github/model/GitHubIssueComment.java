package org.remus.giteabot.repository.github.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Data;
import org.remus.giteabot.repository.model.IssueComment;

/**
 * API response model for a GitHub issue comment.
 * Returned by GET /repos/{owner}/{repo}/issues/{issue_number}/comments
 */
@Data
@JsonIgnoreProperties(ignoreUnknown = true)
public class GitHubIssueComment {

    private String body;
    @JsonProperty("created_at")
    private String createdAt;
    private GitHubUser user;

    public IssueComment toIssueComment() {
        return new IssueComment(user != null ? user.toIssueAuthor() : null, body,
                IssueComment.parseTimestamp(createdAt));
    }
}
