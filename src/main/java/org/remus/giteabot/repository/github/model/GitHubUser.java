package org.remus.giteabot.repository.github.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.Data;
import org.remus.giteabot.repository.model.IssueAuthor;

/**
 * API response model for the user GitHub embeds in issues, issue comments and review comments.
 */
@Data
@JsonIgnoreProperties(ignoreUnknown = true)
public class GitHubUser {
    private Long id;
    private String login;

    /** This user as the author of an issue or issue comment. */
    public IssueAuthor toIssueAuthor() {
        return new IssueAuthor(id != null ? id.toString() : null, login, null);
    }
}
