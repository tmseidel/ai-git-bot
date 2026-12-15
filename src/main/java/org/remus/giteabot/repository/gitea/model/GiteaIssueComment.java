package org.remus.giteabot.repository.gitea.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Data;
import org.remus.giteabot.repository.model.IssueComment;

/**
 * API response model for a Gitea issue comment.
 * Returned by GET /api/v1/repos/{owner}/{repo}/issues/{index}/comments
 */
@Data
@JsonIgnoreProperties(ignoreUnknown = true)
public class GiteaIssueComment {

    private String body;
    @JsonProperty("created_at")
    private String createdAt;
    private GiteaUser user;

    public IssueComment toIssueComment() {
        return new IssueComment(user != null ? user.toIssueAuthor() : null, body,
                IssueComment.parseTimestamp(createdAt));
    }
}
