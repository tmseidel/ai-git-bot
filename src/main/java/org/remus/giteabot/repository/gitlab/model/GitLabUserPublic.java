package org.remus.giteabot.repository.gitlab.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Data;
import org.remus.giteabot.repository.model.IssueAuthor;
import org.remus.giteabot.repository.model.RepositoryUser;

/**
 * API response model for the user a GitLab token authenticates as.
 * Returned by GET /api/v4/user
 */
@Data
@JsonIgnoreProperties(ignoreUnknown = true)
public class GitLabUserPublic {

    private Long id;

    private String username;

    private String name;

    /** The account's primary e-mail address, returned to the user itself and to administrators. */
    private String email;

    /** Returned to the user itself, which the token always is here. */
    @JsonProperty("commit_email")
    private String commitEmail;

    /** The account's profile page, e.g. {@code https://gitlab.com/ai_bot}. */
    @JsonProperty("web_url")
    private String webUrl;

    public RepositoryUser toGitUser() {
        return new RepositoryUser(id.toString(), username, name,
                commitEmail != null ? commitEmail : email, webUrl);
    }

    public IssueAuthor toIssueAuthor() {
        return new IssueAuthor(id != null ? id.toString() : null, username, name);
    }
}
