package org.remus.giteabot.repository.gitea.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Data;
import org.remus.giteabot.repository.model.IssueAuthor;
import org.remus.giteabot.repository.model.RepositoryUser;

/**
 * API response model for the user a Gitea token authenticates as.
 * Returned by GET /api/v1/user
 */
@Data
@JsonIgnoreProperties(ignoreUnknown = true)
public class GiteaUser {

    private Long id;

    private String login;

    @JsonProperty("full_name")
    private String fullName;

    private String email;

    /** The account's profile page, on the server's configured {@code ROOT_URL}. */
    @JsonProperty("html_url")
    private String htmlUrl;

    public RepositoryUser toGitUser() {
        return new RepositoryUser(id.toString(), login, fullName, email, htmlUrl);
    }

    public IssueAuthor toIssueAuthor() {
        return new IssueAuthor(id != null ? id.toString() : null, login, fullName);
    }
}
