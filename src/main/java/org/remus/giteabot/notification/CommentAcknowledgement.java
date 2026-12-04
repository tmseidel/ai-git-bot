package org.remus.giteabot.notification;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.remus.giteabot.admin.RepositoryPlatformFactory;
import org.remus.giteabot.admin.entity.Bot;
import org.remus.giteabot.event.model.WebhookPayload;
import org.remus.giteabot.repository.Reactions;
import org.remus.giteabot.repository.RepositoryApiClient;
import org.remus.giteabot.repository.model.CommentId;
import org.springframework.stereotype.Component;

/**
 * Best-effort 👀 reaction on the comment that triggered a bot action: an issue
 * workflow, a PR-workflow slash command or a review-bot command.
 *
 * <p>Failures (missing permission, provider quirks) are logged and never
 * affect the workflow. Kept out of the orchestrator so it only ever handles
 * repository coordinates, not the repository API surface.</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class CommentAcknowledgement {

    private final RepositoryPlatformFactory repositoryPlatformFactory;

    /** Reacts on the comment that triggered {@code payload}, using the bot's repository client. */
    public void acknowledge(Bot bot, WebhookPayload payload) {
        if (payload.getComment() == null || payload.getComment().getId() == null
                || payload.getRepository() == null || payload.getRepository().getOwner() == null) {
            return;
        }
        CommentId commentId = payload.getComment().getId();
        RepositoryApiClient client;
        try {
            client = repositoryPlatformFactory.getApiClient(bot.getGitIntegration());
        } catch (RuntimeException e) {
            log.warn("[Bot '{}'] Failed to add 👀 reaction to comment #{}: {}",
                    bot.getName(), commentId, e.getMessage());
            return;
        }
        acknowledge(client, payload.getRepository().getOwner().getLogin(),
                payload.getRepository().getName(), commentId);
    }

    /** Reacts on {@code commentId} in {@code owner/repo} through an already resolved client. */
    public static void acknowledge(RepositoryApiClient client, String owner, String repo, CommentId commentId) {
        try {
            client.addReaction(owner, repo, commentId, Reactions.EYES);
        } catch (RuntimeException e) {
            log.warn("Failed to add 👀 reaction to comment #{} in {}/{}: {}", commentId, owner, repo, e.getMessage());
        }
    }
}
