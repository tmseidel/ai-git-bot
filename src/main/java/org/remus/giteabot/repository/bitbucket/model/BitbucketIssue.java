package org.remus.giteabot.repository.bitbucket.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.Data;
import org.remus.giteabot.repository.model.IssueDetails;

/**
 * API response model for a Bitbucket Cloud issue.
 * Returned by GET /repositories/{workspace}/{repo}/issues/{issue_id}
 */
@Data
@JsonIgnoreProperties(ignoreUnknown = true)
public class BitbucketIssue {

    private Long id;
    private String title;
    private BitbucketContent content;
    private String state;
    private Links links;
    private BitbucketAccount reporter;

    public IssueDetails toIssueDetails() {
        String webUrl = links != null && links.getHtml() != null ? links.getHtml().getHref() : null;
        return new IssueDetails(id, title, content != null ? content.text() : null, state, webUrl,
                reporter != null ? reporter.toIssueAuthor() : null);
    }

    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class Links {
        private Link html;
    }

    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class Link {
        private String href;
    }
}
