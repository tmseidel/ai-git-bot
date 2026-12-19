package org.remus.giteabot.repository.github;

import org.jspecify.annotations.Nullable;
import org.remus.giteabot.repository.RepositoryPlatform;
import org.remus.giteabot.repository.model.HttpCredentials;
import org.remus.giteabot.repository.model.PullRequestCommentKind;
import org.remus.giteabot.repository.model.SshCredentials;

import java.time.Duration;
import java.util.Optional;
import java.util.function.Supplier;

/** The platform of a GitHub integration. */
public class GitHubPlatform extends RepositoryPlatform {

    public GitHubPlatform(String baseUrl, String cloneUrl,
                          HttpCredentials httpCredentials,
                          @Nullable Supplier<SshCredentials> sshCredentials,
                          GitHubApiClient client, Duration userTtl, boolean fullClone) {
        super(baseUrl, cloneUrl, httpCredentials, sshCredentials, client, userTtl, fullClone);
    }

    /** A pull request is an issue on GitHub and takes its number. */
    @Override
    public boolean sharesIssueAndPullRequestNumbers() {
        return true;
    }

    @Override
    public Optional<String> getPullRequestWebUrl(String owner, String repo, @Nullable Long number) {
        return number == null ? Optional.empty()
                : repositoryWebUrl(owner, repo).map(base -> base + "/pull/" + number);
    }

    @Override
    public Optional<String> getCommitWebUrl(String owner, String repo, @Nullable String sha) {
        return commitWebUrl(owner, repo, sha, "/commit/");
    }

    @Override
    public Optional<String> getIssueWebUrl(String owner, String repo, @Nullable Long number) {
        return number == null ? Optional.empty()
                : repositoryWebUrl(owner, repo).map(base -> base + "/issues/" + number);
    }

    @Override
    protected Optional<String> commentAnchor(PullRequestCommentKind kind, String commentId) {
        if (!isNumericId(commentId)) {
            return Optional.empty();
        }
        return Optional.of(switch (kind) {
            case PR_COMMENT -> "#issuecomment-";
            case INLINE_COMMENT -> "#discussion_r";
            case REVIEW -> "#pullrequestreview-";
        } + commentId);
    }
}
