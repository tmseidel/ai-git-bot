package org.remus.giteabot.repository.model;

/**
 * Provider-agnostic author of an issue or issue comment.
 *
 * @param id          the provider's account id, the same as {@link RepositoryUser#id()} for the same
 *                    account (Bitbucket: {@code account_id}); may be {@code null}
 * @param username    the login (Gitea, GitHub), username (GitLab) or nickname (Bitbucket); may be
 *                    {@code null}
 * @param displayName the full name; may be {@code null}
 */
public record IssueAuthor(String id, String username, String displayName) {

    /** Stands for an author the provider did not report. */
    public static final IssueAuthor UNKNOWN = new IssueAuthor(null, null, null);

    /** The name to show for the author: the username, else the display name; {@code null} when neither is known. */
    public String name() {
        if (username != null && !username.isBlank()) {
            return username;
        }
        return displayName != null && !displayName.isBlank() ? displayName : null;
    }
}
