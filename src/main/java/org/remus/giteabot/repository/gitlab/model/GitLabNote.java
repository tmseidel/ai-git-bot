package org.remus.giteabot.repository.gitlab.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Data;
import org.remus.giteabot.repository.model.IssueComment;

/**
 * API response model for a GitLab note (comment) on an issue.
 * Returned by GET /api/v4/projects/{id}/issues/{issue_iid}/notes
 */
@Data
@JsonIgnoreProperties(ignoreUnknown = true)
public class GitLabNote {

    private String body;
    @JsonProperty("created_at")
    private String createdAt;
    /** Notes GitLab generates itself, such as "changed the description"; they are not comments. */
    private boolean system;
    private GitLabUserPublic author;

    public IssueComment toIssueComment() {
        return new IssueComment(author != null ? author.toIssueAuthor() : null, body,
                IssueComment.parseTimestamp(createdAt), system);
    }
}
