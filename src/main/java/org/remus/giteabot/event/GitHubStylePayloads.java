package org.remus.giteabot.event;

import org.remus.giteabot.event.model.WebhookPayload;
import org.remus.giteabot.repository.model.CommentId;
import org.remus.giteabot.util.NumberSupport;

import java.util.List;
import java.util.Map;

/**
 * Maps the webhook objects GitHub and Gitea share — Gitea's webhook payloads mirror GitHub's
 * ({@code user}, {@code repository}, {@code pull_request}, {@code comment}) — onto
 * {@link WebhookPayload}. Each method takes the raw JSON value as parsed into maps and lists, and
 * returns {@code null} for a missing ({@code null}) object.
 *
 * <p>Where the two differ, the mapping takes the union: fields only one provider sends are
 * simply absent (and stay {@code null}) in the other's payloads.</p>
 */
public final class GitHubStylePayloads {

    private GitHubStylePayloads() {
    }

    /** A user: {@code id} and {@code login}, falling back to Gitea's {@code username}. */
    public static WebhookPayload.Owner owner(Object raw) {
        Map<String, Object> owner = asMap(raw);
        if (owner == null) {
            return null;
        }
        String login = (String) owner.get("login");
        return WebhookPayload.Owner.of(owner.get("id"), login != null ? login : (String) owner.get("username"));
    }

    /** A list of users. */
    public static List<WebhookPayload.Owner> owners(Object raw) {
        if (!(raw instanceof List<?> owners)) {
            return null;
        }
        return owners.stream().map(GitHubStylePayloads::owner).toList();
    }

    public static WebhookPayload.Repository repository(Object raw) {
        Map<String, Object> repo = asMap(raw);
        if (repo == null) {
            return null;
        }
        WebhookPayload.Repository repository = new WebhookPayload.Repository();
        repository.setId(NumberSupport.toLong(repo.get("id")));
        repository.setName((String) repo.get("name"));
        repository.setFullName((String) repo.get("full_name"));
        repository.setOwner(owner(repo.get("owner")));
        return repository;
    }

    public static WebhookPayload.PullRequest pullRequest(Object raw) {
        Map<String, Object> pr = asMap(raw);
        if (pr == null) {
            return null;
        }
        WebhookPayload.PullRequest pullRequest = new WebhookPayload.PullRequest();
        pullRequest.setId(NumberSupport.toLong(pr.get("id")));
        pullRequest.setNumber(NumberSupport.toLong(pr.get("number")));
        pullRequest.setTitle((String) pr.get("title"));
        pullRequest.setBody((String) pr.get("body"));
        pullRequest.setState((String) pr.get("state"));
        pullRequest.setMerged(pr.get("merged") instanceof Boolean b ? b : null);
        pullRequest.setDiffUrl((String) pr.get("diff_url"));
        pullRequest.setUser(owner(pr.get("user")));
        pullRequest.setAssignee(owner(pr.get("assignee")));
        pullRequest.setAssignees(owners(pr.get("assignees")));
        pullRequest.setRequestedReviewers(owners(pr.get("requested_reviewers")));
        pullRequest.setHead(ref(pr.get("head")));
        pullRequest.setBase(ref(pr.get("base")));
        return pullRequest;
    }

    /**
     * A comment. The inline fields ({@code path}, {@code diff_hunk}, {@code line},
     * {@code pull_request_review_id}) are only present on review comments.
     */
    public static WebhookPayload.Comment comment(Object raw) {
        Map<String, Object> comment = asMap(raw);
        if (comment == null) {
            return null;
        }
        WebhookPayload.Comment c = new WebhookPayload.Comment();
        c.setId(CommentId.NumericCommentId.of(NumberSupport.toLong(comment.get("id"))));
        c.setBody((String) comment.get("body"));
        c.setUser(owner(comment.get("user")));
        c.setPath((String) comment.get("path"));
        c.setDiffHunk((String) comment.get("diff_hunk"));
        c.setLine(NumberSupport.toInteger(comment.get("line")));
        c.setPullRequestReviewId(NumberSupport.toLong(comment.get("pull_request_review_id")));
        return c;
    }

    private static WebhookPayload.Head ref(Object raw) {
        Map<String, Object> ref = asMap(raw);
        if (ref == null) {
            return null;
        }
        WebhookPayload.Head head = new WebhookPayload.Head();
        head.setRef((String) ref.get("ref"));
        head.setSha((String) ref.get("sha"));
        return head;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object raw) {
        return (Map<String, Object>) raw;
    }
}
