package org.remus.giteabot.learning.feedback.model;

import java.util.Locale;
import org.remus.giteabot.util.Digests;

/**
 * Where a feedback record or lesson change came from: the exact command of a comment.
 *
 * <p>The normalized {@code sourceKey} is what makes webhook redelivery harmless. It covers the
 * identity the provider itself gives the comment plus the command's position in it, so the same
 * command can never produce two records — and a missing component makes the submission unsupported
 * rather than silently un-deduplicated.</p>
 *
 * @param gitIntegrationId    Git integration the command arrived through
 * @param botId               bot whose agentic review is being judged
 * @param repoOwner           canonical repository owner
 * @param repoName            canonical repository name
 * @param providerRepositoryId opaque provider repository identity, when the payload exposes one
 * @param subjectKind         {@code PR} or {@code ISSUE}
 * @param subjectNumber       pull-request or issue number inside that repository
 * @param commentKind         {@code PR_COMMENT}, {@code INLINE_COMMENT}, or {@code REVIEW}
 * @param commentId           provider comment identity
 * @param commandPosition     position of the command among the comment's commands of its kind, from 1
 */
public record FeedbackSource(Long gitIntegrationId, Long botId, String repoOwner, String repoName,
                             String providerRepositoryId, SubjectKind subjectKind,
                             Long subjectNumber, String commentKind, String commentId,
                             int commandPosition) {

    public enum SubjectKind {
        PR("pr"),
        ISSUE("issue"),
        /** An action taken in the admin panel; it has no pull request or comment. */
        ADMIN_UI("ui");

        private final String token;

        SubjectKind(String token) {
            this.token = token;
        }

        public String token() {
            return token;
        }
    }

    /** What an admin-panel action carries in place of a comment kind. */
    public static final String ADMIN_UI_KIND = "ADMIN_UI";

    /**
     * The identity of one admin-panel action on a repository's learning data. {@code requestId} is
     * the idempotency key the submitted form carries, so a double submit is one action — exactly as a
     * redelivered webhook is one comment.
     */
    public static FeedbackSource adminUi(Long gitIntegrationId, Long botId, String repoOwner,
                                         String repoName, String providerRepositoryId,
                                         String requestId) {
        return new FeedbackSource(gitIntegrationId, botId, repoOwner, repoName, providerRepositoryId,
                SubjectKind.ADMIN_UI, 0L, ADMIN_UI_KIND, requestId, 1);
    }

    /** Whether this source is an admin-panel action, which is never confirmed on a pull request. */
    public boolean isAdminUi() {
        return subjectKind == SubjectKind.ADMIN_UI;
    }

    /** Whether every component deduplication depends on is present. */
    public boolean isIdentifiable() {
        return gitIntegrationId != null && botId != null
                && repoOwner != null && !repoOwner.isBlank()
                && repoName != null && !repoName.isBlank()
                && subjectKind != null && subjectNumber != null
                && commentKind != null && !commentKind.isBlank()
                && commentId != null && !commentId.isBlank();
    }

    /**
     * Stable, case-normalized identity of the submitting command. Two deliveries of the same
     * comment produce the same keys; two commands never share one. Stored as the SHA-256 hex of
     * {@link #canonicalKey()}, so long repository names fit the fixed-width column.
     */
    public String sourceKey() {
        return Digests.sha256Hex(canonicalKey());
    }

    /**
     * The first command's key carries no position: keys stored before a comment could hold several
     * commands have none, and a redelivery of such a comment must still find its record.
     */
    public String canonicalKey() {
        String comment = String.join("|",
                String.valueOf(gitIntegrationId),
                String.valueOf(botId),
                providerRepositoryId != null && !providerRepositoryId.isBlank()
                        ? "id:" + providerRepositoryId
                        : "name:" + repoOwner.trim().toLowerCase(Locale.ROOT) + "/"
                                + repoName.trim().toLowerCase(Locale.ROOT),
                subjectKind.token(),
                String.valueOf(subjectNumber),
                commentKind.toUpperCase(Locale.ROOT),
                commentId.trim());
        return commandPosition == 1 ? comment : comment + "|" + commandPosition;
    }
}
