package org.remus.giteabot.event;

import org.remus.giteabot.event.model.WebhookPayload;
import org.remus.giteabot.repository.model.CommentId;

/** Minimal {@link WebhookPayload}s for workflow and command-handler tests. */
public final class WebhookPayloads {

    private WebhookPayloads() {
    }

    /** A payload carrying only a comment with {@code body}. */
    public static WebhookPayload commentPayload(String body) {
        WebhookPayload payload = new WebhookPayload();
        WebhookPayload.Comment comment = new WebhookPayload.Comment();
        comment.setBody(body);
        payload.setComment(comment);
        return payload;
    }

    /** A payload carrying the comment {@code commentId} with {@code body} on the repository {@code owner/repo}. */
    public static WebhookPayload commentPayload(String body, CommentId commentId, String owner, String repo) {
        WebhookPayload payload = commentPayload(body);
        payload.getComment().setId(commentId);
        payload.setRepository(repository(owner, repo));
        return payload;
    }

    /** A payload for the pull request {@code number} of {@code owner/repo}, without head or base. */
    public static WebhookPayload pullRequestPayload(String owner, String repo, long number) {
        WebhookPayload payload = new WebhookPayload();
        payload.setRepository(repository(owner, repo));
        WebhookPayload.PullRequest pullRequest = new WebhookPayload.PullRequest();
        pullRequest.setNumber(number);
        payload.setPullRequest(pullRequest);
        return payload;
    }

    private static WebhookPayload.Repository repository(String owner, String repo) {
        WebhookPayload.Repository repository = new WebhookPayload.Repository();
        repository.setName(repo);
        WebhookPayload.Owner ownerUser = new WebhookPayload.Owner();
        ownerUser.setLogin(owner);
        repository.setOwner(ownerUser);
        return repository;
    }
}
