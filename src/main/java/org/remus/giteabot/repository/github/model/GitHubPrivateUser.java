package org.remus.giteabot.repository.github.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Data;
import org.remus.giteabot.repository.model.RepositoryUser;

/**
 * API response model for the user a GitHub token authenticates as.
 * Returned by GET /user
 */
@Data
@JsonIgnoreProperties(ignoreUnknown = true)
public class GitHubPrivateUser {

    private Long id;

    private String login;

    private String name;

    /** Only the address the account made public in its profile. */
    private String email;

    /** The account's profile page on the web host, e.g. {@code https://github.com/ai-bot}. */
    @JsonProperty("html_url")
    private String htmlUrl;

    /**
     * @param commitEmail the address to commit with, or {@code null} for
     *                    {@link RepositoryUser#FALLBACK_EMAIL}
     */
    public RepositoryUser toGitUser(String commitEmail) {
        return new RepositoryUser(id == null ? null : id.toString(), login, name, commitEmail, htmlUrl);
    }
}
