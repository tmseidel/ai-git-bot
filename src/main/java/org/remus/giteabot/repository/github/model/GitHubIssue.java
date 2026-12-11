package org.remus.giteabot.repository.github.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Data;
import org.remus.giteabot.repository.model.IssueDetails;

import java.util.List;

/**
 * API response model for a GitHub issue.
 * Returned by GET /repos/{owner}/{repo}/issues/{issue_number} and, as items, by GET /search/issues
 */
@Data
@JsonIgnoreProperties(ignoreUnknown = true)
public class GitHubIssue {

    private Long number;
    private String title;
    private String body;
    private String state;
    @JsonProperty("html_url")
    private String htmlUrl;
    private GitHubUser user;

    public IssueDetails toIssueDetails() {
        return new IssueDetails(number, title, body, state, htmlUrl, user != null ? user.toIssueAuthor() : null);
    }

    /** Returned by GET /search/issues. */
    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class SearchResult {
        private List<GitHubIssue> items;
    }
}
