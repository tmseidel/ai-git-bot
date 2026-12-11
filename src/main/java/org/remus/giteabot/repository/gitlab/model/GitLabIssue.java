package org.remus.giteabot.repository.gitlab.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Data;
import org.remus.giteabot.repository.model.IssueDetails;

/**
 * API response model for a GitLab issue.
 * Returned by GET /api/v4/projects/{id}/issues/{issue_iid} and, as a list, by
 * GET /api/v4/projects/{id}/issues
 */
@Data
@JsonIgnoreProperties(ignoreUnknown = true)
public class GitLabIssue {

    /** The project-scoped number users refer to the issue by. */
    private Long iid;
    private String title;
    private String description;
    private String state;
    @JsonProperty("web_url")
    private String webUrl;
    private GitLabUserPublic author;

    public IssueDetails toIssueDetails() {
        return new IssueDetails(iid, title, description, state, webUrl,
                author != null ? author.toIssueAuthor() : null);
    }
}
