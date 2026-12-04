package org.remus.giteabot.repository.github;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.remus.giteabot.admin.entity.Bot;
import org.remus.giteabot.event.BotAccountResolver;
import org.remus.giteabot.event.GitHubStylePayloads;
import org.remus.giteabot.event.WebhookSignatures;
import org.remus.giteabot.event.WebhookTranslator;
import org.remus.giteabot.event.model.BotIdentity;
import org.remus.giteabot.event.model.WebhookEvent;
import org.remus.giteabot.event.model.WebhookEventKind;
import org.remus.giteabot.event.model.WebhookPayload;
import org.remus.giteabot.repository.model.RepositoryType;
import org.remus.giteabot.util.NumberSupport;
import org.springframework.stereotype.Component;

import java.util.Map;

/**
 * Translates GitHub webhooks into provider-neutral {@link WebhookEvent}s.
 * <p>
 * GitHub event types are delivered via the {@code X-GitHub-Event} header.
 * Supported events: pull_request, issue_comment, pull_request_review,
 * pull_request_review_comment, issues.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class GitHubWebhookTranslator implements WebhookTranslator {

    static final String EVENT_HEADER = "X-GitHub-Event";

    private final BotAccountResolver botAccountResolver;

    @Override
    public RepositoryType providerType() {
        return RepositoryType.GITHUB;
    }

    /** GitHub signs the body: {@code X-Hub-Signature-256: sha256=<hex hmac>}. */
    @Override
    public boolean verifySignature(String signingSecret, Map<String, String> headers, byte[] rawBody) {
        return WebhookSignatures.matches("sha256=" + WebhookSignatures.hmacSha256Hex(signingSecret, rawBody),
                headers.get("X-Hub-Signature-256"));
    }

    @Override
    public WebhookEvent translate(Bot bot, Map<String, String> headers, Map<String, Object> payload) {
        String eventType = headers.get(EVENT_HEADER);
        if (eventType == null) {
            log.warn("Missing {} header for GitHub webhook", EVENT_HEADER);
            return WebhookEvent.ignored("missing " + EVENT_HEADER + " header");
        }

        log.debug("Processing GitHub event: {} (action={}) for bot '{}'", eventType, payload.get("action"), bot.getName());

        WebhookPayload webhookPayload = translatePayload(eventType, payload);
        if (webhookPayload == null) {
            return WebhookEvent.ignored("unhandled GitHub event type '" + eventType + "'");
        }

        // Every event is about a pull request or an issue; a payload carrying neither is malformed.
        if (webhookPayload.getPullRequest() == null && webhookPayload.getIssue() == null) {
            return WebhookEvent.ignored("GitHub " + eventType + " event without a pull request or issue");
        }

        BotIdentity identity = botAccountResolver.resolve(bot, null).orElse(null);
        if (identity == null) {
            return WebhookEvent.ignored(BotAccountResolver.UNRESOLVED);
        }
        String action = (String) payload.get("action");
        return switch (eventType) {
            case "pull_request" -> classifyPullRequest(identity, action, webhookPayload, payload);
            case "issue_comment" -> classifyIssueComment(identity, action, webhookPayload);
            case "pull_request_review" -> "submitted".equals(action)
                    ? WebhookEvent.of(WebhookEventKind.PR_REVIEW_SUBMITTED, webhookPayload, identity)
                    : WebhookEvent.ignored("pull_request_review action '" + action + "' is not 'submitted'");
            case "pull_request_review_comment" -> "created".equals(action)
                    ? WebhookEvent.of(WebhookEventKind.PR_INLINE_COMMENT, webhookPayload, identity)
                    : WebhookEvent.ignored("review comment action '" + action + "' is not 'created'");
            case "issues" -> classifyIssue(identity, action, webhookPayload, payload);
            default -> WebhookEvent.ignored("unhandled GitHub event type '" + eventType + "'");
        };
    }

    // ---- Classification ----

    private WebhookEvent classifyPullRequest(BotIdentity identity, String action, WebhookPayload payload,
                                             Map<String, Object> raw) {
        return switch (action != null ? action : "") {
            case "opened" -> WebhookEvent.of(WebhookEventKind.PR_OPENED, payload, identity);
            case "reopened" -> WebhookEvent.of(WebhookEventKind.PR_REOPENED, payload, identity);
            case "synchronize" -> WebhookEvent.of(WebhookEventKind.PR_SYNCHRONIZED, payload, identity);
            case "closed" -> WebhookEvent.of(WebhookEventKind.PR_CLOSED, payload, identity);
            case "review_requested" -> identity.is(payload.getRequestedReviewer())
                    ? WebhookEvent.of(WebhookEventKind.PR_REVIEWER_ADDED, payload, identity)
                    : WebhookEvent.ignored("review requested from someone other than the bot");
            // GitHub sends one "assigned" event per assignee and names the user just assigned
            // in the top-level "assignee", so someone else being assigned later is ignored.
            case "assigned" -> identity.is(GitHubStylePayloads.owner(raw.get("assignee")))
                    ? WebhookEvent.of(WebhookEventKind.PR_ASSIGNED, payload, identity)
                    : WebhookEvent.ignored("pull request assigned to someone other than the bot");
            default -> WebhookEvent.ignored("unhandled GitHub pull_request action '" + action + "'");
        };
    }

    /**
     * GitHub delivers pull request conversation comments as {@code issue_comment} events
     * on the pull request's issue; {@code issue.pull_request} tells them apart from
     * comments on plain issues.
     */
    private WebhookEvent classifyIssueComment(BotIdentity identity, String action, WebhookPayload payload) {
        if (!"created".equals(action)) {
            return WebhookEvent.ignored("comment action '" + action + "' is not 'created'");
        }
        if (payload.getIssue() != null && payload.getIssue().getPullRequest() != null) {
            return WebhookEvent.of(WebhookEventKind.PR_COMMENT, payload, identity);
        }
        return WebhookEvent.of(WebhookEventKind.ISSUE_COMMENT, payload, identity);
    }

    private WebhookEvent classifyIssue(BotIdentity identity, String action, WebhookPayload payload,
                                       Map<String, Object> raw) {
        return switch (action != null ? action : "") {
            case "assigned" -> payload.getIssue() != null && botWasAssigned(identity, payload, raw)
                    ? WebhookEvent.of(WebhookEventKind.ISSUE_ASSIGNED, payload, identity)
                    : WebhookEvent.ignored("issue assigned to someone other than the bot");
            case "opened" -> WebhookEvent.of(WebhookEventKind.ISSUE_OPENED, payload, identity);
            case "reopened" -> WebhookEvent.of(WebhookEventKind.ISSUE_REOPENED, payload, identity);
            default -> WebhookEvent.ignored("unhandled GitHub issues action '" + action + "'");
        };
    }

    /**
     * GitHub sends one "assigned" event per assignee, naming the user just assigned in the
     * top-level "assignee". {@code issue.assignee} is only the issue's first assignee: going
     * by it would miss the bot being added second, and re-trigger it whenever someone else is
     * added to an issue it is already first on. It is the fallback for payloads without the
     * top-level field.
     */
    private boolean botWasAssigned(BotIdentity identity, WebhookPayload payload, Map<String, Object> raw) {
        WebhookPayload.Owner assigned = GitHubStylePayloads.owner(raw.get("assignee"));
        return identity.is(assigned != null ? assigned : payload.getIssue().getAssignee());
    }

    // ---- GitHub → WebhookPayload translation ----

    WebhookPayload translatePayload(String eventType, Map<String, Object> raw) {
        return switch (eventType) {
            case "pull_request" -> translatePullRequestEvent(raw);
            case "issue_comment" -> translateIssueCommentEvent(raw);
            case "pull_request_review" -> translatePullRequestReviewEvent(raw);
            case "pull_request_review_comment" -> translatePullRequestReviewCommentEvent(raw);
            case "issues" -> translateIssuesEvent(raw);
            default -> null;
        };
    }

    private WebhookPayload translatePullRequestEvent(Map<String, Object> raw) {
        WebhookPayload payload = new WebhookPayload();
        payload.setSender(GitHubStylePayloads.owner(raw.get("sender")));
        payload.setRepository(GitHubStylePayloads.repository(raw.get("repository")));
        payload.setPullRequest(GitHubStylePayloads.pullRequest(raw.get("pull_request")));
        payload.setRequestedReviewer(GitHubStylePayloads.owner(raw.get("requested_reviewer")));
        if (payload.getPullRequest() != null) {
            payload.setNumber(payload.getPullRequest().getNumber());
        }
        return payload;
    }

    @SuppressWarnings("unchecked")
    private WebhookPayload translateIssueCommentEvent(Map<String, Object> raw) {
        WebhookPayload payload = new WebhookPayload();
        payload.setSender(GitHubStylePayloads.owner(raw.get("sender")));
        payload.setRepository(GitHubStylePayloads.repository(raw.get("repository")));
        payload.setComment(GitHubStylePayloads.comment(raw.get("comment")));
        payload.setIssue(extractIssue((Map<String, Object>) raw.get("issue")));
        return payload;
    }

    @SuppressWarnings("unchecked")
    private WebhookPayload translatePullRequestReviewEvent(Map<String, Object> raw) {
        WebhookPayload payload = new WebhookPayload();
        payload.setSender(GitHubStylePayloads.owner(raw.get("sender")));
        payload.setRepository(GitHubStylePayloads.repository(raw.get("repository")));
        payload.setPullRequest(GitHubStylePayloads.pullRequest(raw.get("pull_request")));
        payload.setReview(extractReview((Map<String, Object>) raw.get("review")));
        if (payload.getPullRequest() != null) {
            payload.setNumber(payload.getPullRequest().getNumber());
        }
        return payload;
    }

    private WebhookPayload translatePullRequestReviewCommentEvent(Map<String, Object> raw) {
        WebhookPayload payload = new WebhookPayload();
        payload.setSender(GitHubStylePayloads.owner(raw.get("sender")));
        payload.setRepository(GitHubStylePayloads.repository(raw.get("repository")));
        payload.setPullRequest(GitHubStylePayloads.pullRequest(raw.get("pull_request")));
        payload.setComment(GitHubStylePayloads.comment(raw.get("comment")));
        if (payload.getPullRequest() != null) {
            payload.setNumber(payload.getPullRequest().getNumber());
        }
        return payload;
    }

    @SuppressWarnings("unchecked")
    private WebhookPayload translateIssuesEvent(Map<String, Object> raw) {
        WebhookPayload payload = new WebhookPayload();
        payload.setSender(GitHubStylePayloads.owner(raw.get("sender")));
        payload.setRepository(GitHubStylePayloads.repository(raw.get("repository")));
        payload.setIssue(extractIssue((Map<String, Object>) raw.get("issue")));
        return payload;
    }

    // ---- Extraction helpers ----

    @SuppressWarnings("unchecked")
    private WebhookPayload.Issue extractIssue(Map<String, Object> issue) {
        if (issue == null) return null;
        WebhookPayload.Issue i = new WebhookPayload.Issue();
        i.setNumber(NumberSupport.toLong(issue.get("number")));
        i.setTitle((String) issue.get("title"));
        i.setBody((String) issue.get("body"));
        i.setUser(GitHubStylePayloads.owner(issue.get("user")));
        // Native GitHub "issues" payloads do not include "ref". We still map it when present
        // to support translated/custom payloads that supply an explicit issue base branch.
        i.setRef((String) issue.get("ref"));
        if (issue.containsKey("pull_request") && issue.get("pull_request") != null) {
            WebhookPayload.IssuePullRequest ipr = new WebhookPayload.IssuePullRequest();
            Map<String, Object> prLink = (Map<String, Object>) issue.get("pull_request");
            ipr.setMerged(prLink.get("merged_at") != null ? Boolean.TRUE : null);
            i.setPullRequest(ipr);
        }
        i.setAssignee(GitHubStylePayloads.owner(issue.get("assignee")));
        i.setAssignees(GitHubStylePayloads.owners(issue.get("assignees")));
        return i;
    }

    private WebhookPayload.Review extractReview(Map<String, Object> review) {
        if (review == null) return null;
        WebhookPayload.Review r = new WebhookPayload.Review();
        r.setId(NumberSupport.toLong(review.get("id")));
        r.setType((String) review.get("state"));
        r.setContent((String) review.get("body"));
        return r;
    }
}
