package org.remus.giteabot.repository.gitea.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Data;
import org.remus.giteabot.repository.model.IssueDetails;

/**
 * API response model for a Gitea issue.
 * Returned by GET /api/v1/repos/{owner}/{repo}/issues/{index} and, as a list, by
 * GET /api/v1/repos/{owner}/{repo}/issues
 */
@Data
@JsonIgnoreProperties(ignoreUnknown = true)
public class GiteaIssue {

    private Long number;
    private String title;
    private String body;
    private String state;
    @JsonProperty("html_url")
    private String htmlUrl;
    private GiteaUser user;

    public IssueDetails toIssueDetails() {
        return new IssueDetails(number, title, body, state, htmlUrl, user != null ? user.toIssueAuthor() : null);
    }
}
