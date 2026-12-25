package org.remus.giteabot.prworkflow.agentreview;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.remus.giteabot.admin.entity.Bot;
import org.remus.giteabot.eventhook.EventHookPublisher;
import org.remus.giteabot.eventhook.model.EventHookEventType;
import org.remus.giteabot.prworkflow.agentreview.model.InlineCommentMode;
import org.remus.giteabot.repository.DeliveryFailures;
import org.remus.giteabot.repository.RepositoryApiClient;
import org.remus.giteabot.repository.model.InlineComment;
import org.remus.giteabot.repository.model.PostReviewAction;
import org.remus.giteabot.review.structured.DiffLineLocator;
import org.remus.giteabot.review.structured.ReviewCommentRenderer;
import org.remus.giteabot.review.structured.ReviewLinkStyle;
import org.remus.giteabot.review.structured.ReviewPublicationService;
import org.remus.giteabot.review.structured.StructuredReviewService;
import org.remus.giteabot.review.structured.entity.ReviewPublication;
import org.remus.giteabot.review.structured.model.CodeSuggestion;
import org.remus.giteabot.review.structured.model.DiffLine;
import org.remus.giteabot.review.structured.model.FinalizedReview;
import org.remus.giteabot.review.structured.model.InlineContent;
import org.remus.giteabot.review.structured.model.PostedInline;
import org.remus.giteabot.review.structured.model.ReviewConclusion;
import org.remus.giteabot.review.structured.model.ReviewPublicationState;
import org.remus.giteabot.review.structured.model.ReviewSide;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/**
 * Publishes one finalized agentic review: loads the stored record, renders it, records the delivery
 * intent, posts it with the formal decision the server computes from the persisted findings, and
 * reports the outcome.
 *
 * <p>Publication is a pure function of the stored review, so a renderer change, a retry after a
 * failed delivery or an outgoing webhook all describe the same review — republishing never calls
 * the model. The intent is committed before the Git call: a crash leaves a visible {@code PENDING}
 * row rather than a silently missing review, and an unknown outcome is recorded as
 * {@code UNCERTAIN} instead of being retried into a duplicate.</p>
 *
 * <p>No path posts a review whose earlier delivery is {@code PUBLISHED}, {@code PENDING} or
 * {@code UNCERTAIN}: the first publication and a republish alike stop with
 * {@link PublicationOutcome#ALREADY_PUBLISHED} or {@link PublicationOutcome#UNRESOLVED}. Only
 * {@link #republishConfirmedNotDelivered} — a person checked the pull request — overrides an
 * unresolved delivery.</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ReviewPublisher {

    private final StructuredReviewService reviewService;
    private final ReviewPublicationService publicationService;
    private final ReviewCommentRenderer renderer;
    private final EventHookPublisher eventHookPublisher;

    /**
     * Everything one delivery needs. {@code expectedHeadSha} pins the revision the review describes;
     * a moved head stops the publication ({@link PublicationOutcome#HEAD_MOVED}) instead of posting
     * a stale review.
     */
    public record PublicationRequest(
            RepositoryApiClient client,
            Bot bot,
            String owner,
            String repo,
            Long prNumber,
            String outputReference,
            boolean enableFormalDecision,
            AgentReviewService.SeverityThresholds thresholds,
            ReviewLinkStyle linkStyle,
            String provider,
            String channel,
            String expectedHeadSha,
            Supplier<String> currentHeadSha,
            BooleanSupplier cancelled,
            String feedbackHint,
            InlineCommentMode inlineComments) {
    }

    /** What a delivery attempt did. Nothing posted is not the same as something failed. */
    public enum PublicationOutcome {
        PUBLISHED,
        /** Deliberately not posted: the run was cancelled before publication. */
        CANCELLED,
        /** Not posted because the stored review is missing; nothing was cancelled. */
        SUPPRESSED,
        /**
         * Deliberately not posted: commits were pushed while the review ran, so it describes a
         * revision the pull request no longer has.
         */
        HEAD_MOVED,
        /** Already on the pull request; a second copy would duplicate it. */
        ALREADY_PUBLISHED,
        /**
         * An earlier delivery is {@code PENDING} or {@code UNCERTAIN} and may already be on the pull
         * request. Nothing is posted until a person confirms it is not.
         */
        UNRESOLVED
    }

    /**
     * @param reason        why nothing was posted, for the run log; {@code null} when it was published
     * @param currentHeadSha the pull request's head at publication time when it had moved
     *                       ({@link PublicationOutcome#HEAD_MOVED}); {@code null} otherwise
     */
    public record Publication(PublicationOutcome outcome, String reason, String currentHeadSha) {

        public Publication(PublicationOutcome outcome, String reason) {
            this(outcome, reason, null);
        }

        static Publication published() {
            return new Publication(PublicationOutcome.PUBLISHED, null);
        }

        static Publication cancelled() {
            return new Publication(PublicationOutcome.CANCELLED,
                    "the run was cancelled before publication");
        }

        static Publication suppressed(String reason) {
            return new Publication(PublicationOutcome.SUPPRESSED, reason);
        }

        static Publication headMoved(String expectedHeadSha, String currentHeadSha) {
            return new Publication(PublicationOutcome.HEAD_MOVED, "the pull request head moved from "
                    + expectedHeadSha + " to " + currentHeadSha, currentHeadSha);
        }

        public boolean isPublished() {
            return outcome == PublicationOutcome.PUBLISHED;
        }
    }

    /** Publishes a finalized review that has no earlier delivery that may have arrived. */
    public Publication publish(PublicationRequest request) {
        return deliver(request, false);
    }

    /**
     * Retries a delivery that definitely failed, by rerendering the same stored review. A published
     * review is not reposted — updating a bot-owned comment is a separate, deliberate action — and a
     * {@code PENDING} or {@code UNCERTAIN} delivery is answered with
     * {@link PublicationOutcome#UNRESOLVED}: whether it arrived is for a person to check.
     */
    public Publication republish(PublicationRequest request) {
        return deliver(request, false);
    }

    /**
     * Retries after a person checked the pull request and found no copy of an earlier
     * {@code PENDING} or {@code UNCERTAIN} delivery; those deliveries are recorded as
     * {@code FAILED}. A {@code PUBLISHED} delivery still blocks.
     */
    public Publication republishConfirmedNotDelivered(PublicationRequest request) {
        return deliver(request, true);
    }

    private Publication deliver(PublicationRequest request, boolean confirmedNotDelivered) {
        FinalizedReview review = reviewService.findFinalizedByReference(request.outputReference())
                .orElse(null);
        if (review == null) {
            // Never publish what could not be persistently finalized: the comment would be the only
            // witness of a review the application cannot reproduce.
            log.error("Finalized agentic review {} is missing; nothing will be published",
                    request.outputReference());
            return Publication.suppressed("the finalized review record is missing");
        }
        String body = render(request, review, Map.of());
        ReviewPublicationService.Start start = publicationService.start(review.reference(),
                request.provider(), request.channel(), body, confirmedNotDelivered);
        if (!start.isStarted()) {
            return refused(review, start.blockedBy());
        }
        ReviewPublication publication = start.publication();

        Publication suppression = suppression(request);
        if (suppression != null) {
            publicationService.finish(publication.getId(), ReviewPublicationState.SUPPRESSED, null);
            log.info("Agentic review {} suppressed: {}", review.reference(), suppression.reason());
            return suppression;
        }

        // Before the review itself: a formal decision has to stay the bot's latest review.
        Map<String, String> inline = postInline(request, review);
        if (!inline.isEmpty()) {
            body = render(request, review, inline);
            publicationService.updateBody(publication.getId(), body);
        }
        PostReviewAction action = request.enableFormalDecision()
                ? decision(review, request.thresholds()) : PostReviewAction.NONE;
        try {
            if (request.enableFormalDecision()) {
                request.client().postReview(request.owner(), request.repo(), request.prNumber(), body, action);
            } else {
                // Without a formal decision the review would be a COMMENT review, which replaces the
                // bot's earlier approve / request-changes verdict on Gitea and GitHub: the findings go
                // out as an ordinary pull-request comment instead.
                request.client().postPullRequestComment(request.owner(), request.repo(),
                        request.prNumber(), body);
            }
            publicationService.finish(publication.getId(), ReviewPublicationState.PUBLISHED, null);
            if (action != PostReviewAction.NONE) {
                log.info("Agentic review {} posted formal decision {} for PR #{} in {}/{}",
                        review.reference(), action, request.prNumber(), request.owner(), request.repo());
            }
        } catch (RuntimeException e) {
            ReviewPublicationState state = classify(e);
            // An uncertain outcome means the provider may already have taken the review. Posting the
            // fallback comment then puts the same findings on the pull request twice, which is the
            // duplicate this class exists to prevent — so only a definite refusal falls back.
            if (action == PostReviewAction.NONE || state == ReviewPublicationState.UNCERTAIN) {
                publicationService.finish(publication.getId(), state, null);
                if (state == ReviewPublicationState.UNCERTAIN) {
                    log.warn("Delivery of agentic review {} is uncertain ({}); no fallback is attempted. "
                                    + "Check the pull request: only a confirmed republish posts it again",
                            review.reference(), e.getMessage());
                }
                throw e;
            }
            // The findings survive a refused formal submission; the stored review is unchanged.
            log.warn("Failed to post formal review {} for {} on PR #{} in {}/{}: {} — "
                            + "falling back to a plain review comment",
                    action, review.reference(), request.prNumber(), request.owner(), request.repo(),
                    e.getMessage());
            try {
                request.client().postReviewComment(request.owner(), request.repo(), request.prNumber(),
                        body);
                publicationService.finish(publication.getId(), ReviewPublicationState.PUBLISHED, null);
            } catch (RuntimeException fallback) {
                publicationService.finish(publication.getId(), classify(fallback), null);
                throw fallback;
            }
        }

        resolveFixedThreads(request, review);
        publishFindingEvents(request.bot(), review, request.owner(), request.repo(), request.prNumber());
        log.info("Agentic review {} published for PR #{} in {}/{} ({} finding(s))",
                review.reference(), request.prNumber(), request.owner(), request.repo(),
                review.findings().size());
        return Publication.published();
    }

    private String render(PublicationRequest request, FinalizedReview review, Map<String, String> inline) {
        String rendered = renderer.render(review, request.linkStyle(), language(request), inline);
        return request.feedbackHint() == null ? rendered : rendered + "\n\n" + request.feedbackHint();
    }

    private static String language(PublicationRequest request) {
        return request.bot() == null ? null : request.bot().getLanguage();
    }

    /**
     * Posts the findings, or only their suggested changes, on the lines they are about. Failures are
     * only logged: the review comment shows in full whatever is not posted here. A comment that is
     * already on the pull request for the finding, or for the one it carries over, is not repeated.
     *
     * @return the findings the review comment only has to list, as
     *         {@link ReviewCommentRenderer#render(FinalizedReview, ReviewLinkStyle, String, Map)} takes
     *         them
     */
    private Map<String, String> postInline(PublicationRequest request, FinalizedReview review) {
        if (request.inlineComments() == InlineCommentMode.OFF || review.findings().isEmpty()) {
            return Map.of();
        }
        try {
            if (request.inlineComments() == InlineCommentMode.SUGGESTIONS) {
                postSuggestions(request, review);
                return Map.of();
            }
            return postFindings(request, review);
        } catch (RuntimeException e) {
            log.warn("Could not post the inline comments of agentic review {} on PR #{} in {}/{}: {}",
                    review.reference(), request.prNumber(), request.owner(), request.repo(), e.getMessage());
            return Map.of();
        }
    }

    private void postSuggestions(PublicationRequest request, FinalizedReview review) {
        if (!request.client().supportsInlineSuggestions()) {
            return;
        }
        Map<String, PostedInline> earlier = reviewService.findPostedInline(review.reference());
        Map<String, InlineComment> comments = new LinkedHashMap<>();
        for (FinalizedReview.Finding finding : review.findings()) {
            if (finding.suggestion() != null
                    && !isPosted(finding, earlier.get(finding.reference()), InlineContent.SUGGESTION)) {
                comments.put(finding.reference(), suggestionComment(finding.suggestion(),
                        renderer.renderSuggestionComment(finding), true));
            }
        }
        post(request, review, comments, InlineContent.SUGGESTION);
    }

    private Map<String, String> postFindings(PublicationRequest request, FinalizedReview review) {
        Map<String, PostedInline> earlier = reviewService.findPostedInline(review.reference());
        DiffLineLocator diff = DiffLineLocator.of(request.client()
                .getPullRequestDiff(request.owner(), request.repo(), request.prNumber()));
        Map<String, String> inline = new HashMap<>();
        Map<String, InlineComment> comments = new LinkedHashMap<>();
        for (FinalizedReview.Finding finding : review.findings()) {
            PostedInline comment = earlier.get(finding.reference());
            if (isPosted(finding, comment, InlineContent.FINDING)) {
                inline.put(finding.reference(), comment.reference());
            } else {
                findingComment(request, finding, diff)
                        .ifPresent(created -> comments.put(finding.reference(), created));
            }
        }
        post(request, review, comments, InlineContent.FINDING)
                .forEach(reference -> inline.put(reference, reference));
        return inline;
    }

    private static boolean isPosted(FinalizedReview.Finding finding, PostedInline comment, InlineContent content) {
        return comment != null && comment.covers(content, finding.suggestion());
    }

    /** Posts the comments, given by finding reference, and returns the references of those that arrived. */
    private List<String> post(PublicationRequest request, FinalizedReview review,
                              Map<String, InlineComment> comments, InlineContent content) {
        if (comments.isEmpty()) {
            return List.of();
        }
        List<InlineComment> posted = request.client().postInlineComments(request.owner(), request.repo(),
                request.prNumber(), request.expectedHeadSha(), List.copyOf(comments.values()));
        List<String> references = comments.entrySet().stream()
                .filter(comment -> posted.contains(comment.getValue()))
                .map(Map.Entry::getKey)
                .toList();
        reviewService.markPostedInline(review.reference(), references, content);
        return references;
    }

    /** Resolves the threads of the findings this re-review found fixed; a failure is only logged. */
    private void resolveFixedThreads(PublicationRequest request, FinalizedReview review) {
        if (review.followUp() == null || review.followUp().resolved().isEmpty()) {
            return;
        }
        try {
            List<String> fixed = reviewService.findInlineOfResolved(review.reference());
            if (fixed.isEmpty()) {
                return;
            }
            List<String> threads = request.client().findOpenInlineThreads(request.owner(), request.repo(),
                    request.prNumber(), comment -> fixed.stream()
                            .anyMatch(reference -> ReviewCommentRenderer.isInlineCommentOf(comment, reference)));
            threads.forEach(thread -> resolveThread(request, thread));
        } catch (RuntimeException e) {
            log.warn("Could not look up the threads of fixed findings on PR #{} in {}/{}: {}",
                    request.prNumber(), request.owner(), request.repo(), e.getMessage());
        }
    }

    private static void resolveThread(PublicationRequest request, String thread) {
        try {
            request.client().resolveInlineThread(request.owner(), request.repo(), request.prNumber(), thread);
            log.info("Resolved thread {} of a fixed finding on PR #{} in {}/{}", thread, request.prNumber(),
                    request.owner(), request.repo());
        } catch (RuntimeException e) {
            log.warn("Could not resolve thread {} of a fixed finding on PR #{} in {}/{}: {}", thread,
                    request.prNumber(), request.owner(), request.repo(), e.getMessage());
        }
    }

    /**
     * The finding on the lines it wants to replace, or else on the last line of its first location in
     * the diff. When the diff shows none of its lines, it goes on the first changed file it names.
     */
    private Optional<InlineComment> findingComment(PublicationRequest request, FinalizedReview.Finding finding,
                                                   DiffLineLocator diff) {
        boolean applicable = request.client().supportsInlineSuggestions();
        String text = renderer.renderInlineFinding(finding, request.linkStyle(), language(request), !applicable);
        if (finding.suggestion() != null) {
            return Optional.of(suggestionComment(finding.suggestion(), text, applicable));
        }
        return onLine(finding, diff, text).or(() -> onFile(finding, diff, text));
    }

    private static Optional<InlineComment> onLine(FinalizedReview.Finding finding, DiffLineLocator diff,
                                                  String text) {
        return finding.locations().stream()
                .filter(location -> location.side() == ReviewSide.HEAD && location.startLine() != null)
                .flatMap(location -> diff.lastShownLine(location.path(), location.startLine(),
                        location.endLine() == null ? location.startLine() : location.endLine()).stream())
                .findFirst()
                .map(line -> comment(line, text, false));
    }

    private static Optional<InlineComment> onFile(FinalizedReview.Finding finding, DiffLineLocator diff,
                                                  String text) {
        return finding.locations().stream()
                .filter(location -> location.side() == ReviewSide.HEAD)
                .flatMap(location -> diff.firstShownLine(location.path()).stream())
                .findFirst()
                .map(line -> comment(line, text, true));
    }

    private static InlineComment comment(DiffLine line, String text, boolean wholeFile) {
        return new InlineComment(line.path(), line.oldPath(), line.number(), line.number(), line.oldNumber(),
                line.length(), text, null, wholeFile);
    }

    private static InlineComment suggestionComment(CodeSuggestion suggestion, String text, boolean applicable) {
        return new InlineComment(suggestion.path(), suggestion.oldPath(), suggestion.startLine(),
                suggestion.endLine(), suggestion.oldEndLine(),
                CodeSuggestion.lines(suggestion.original()).getLast().length(), text,
                applicable ? suggestion.replacement() : null);
    }

    private static Publication refused(FinalizedReview review, ReviewPublicationState blockedBy) {
        if (blockedBy == ReviewPublicationState.PUBLISHED) {
            log.info("Agentic review {} is already published; refusing to post a duplicate. "
                    + "Update the existing comment instead.", review.reference());
            return new Publication(PublicationOutcome.ALREADY_PUBLISHED,
                    "the review is already published on this pull request");
        }
        log.warn("Agentic review {} has a {} delivery that may already be on the pull request; "
                + "not posting again until a person confirms it is not", review.reference(), blockedBy);
        return new Publication(PublicationOutcome.UNRESOLVED, "an earlier delivery is "
                + blockedBy.name().toLowerCase(Locale.ROOT)
                + " and may already be on the pull request; check it before republishing");
    }

    /**
     * Why this publication must not happen, or {@code null} when it may. A cancelled run and a
     * moved head both mean the review no longer describes the pull request it would be posted on:
     * the record stays stored, the delivery is suppressed.
     */
    private static Publication suppression(PublicationRequest request) {
        if (request.cancelled() != null && request.cancelled().getAsBoolean()) {
            return Publication.cancelled();
        }
        if (request.expectedHeadSha() == null || request.expectedHeadSha().isBlank()
                || request.currentHeadSha() == null) {
            return null;
        }
        String current = request.currentHeadSha().get();
        if (current != null && !current.isBlank() && !current.equals(request.expectedHeadSha())) {
            return Publication.headMoved(request.expectedHeadSha(), current);
        }
        return null;
    }

    /**
     * A definite refusal is retryable as {@code FAILED}; an outcome the provider may still have
     * applied is {@code UNCERTAIN}, since claiming {@code FAILED} there would invite a duplicate
     * comment. See {@link DeliveryFailures}.
     */
    static ReviewPublicationState classify(RuntimeException failure) {
        return DeliveryFailures.isDefiniteRefusal(failure)
                ? ReviewPublicationState.FAILED : ReviewPublicationState.UNCERTAIN;
    }

    /**
     * Formal decision from the persisted severity totals and the configured thresholds. An
     * inconclusive review never approves, and an AI cannot supply a decision of its own.
     */
    static PostReviewAction decision(FinalizedReview review,
                                     AgentReviewService.SeverityThresholds thresholds) {
        if (review.conclusion() == ReviewConclusion.INCONCLUSIVE || thresholds == null) {
            return PostReviewAction.NONE;
        }
        boolean anyConfigured = thresholds.blocker() != null
                || thresholds.medium() != null
                || thresholds.low() != null;
        if (!anyConfigured) {
            return PostReviewAction.NONE;
        }
        FinalizedReview.SeverityCounts counts = review.counts();
        if (thresholds.blocker() != null && counts.blocker() > thresholds.blocker()) {
            return PostReviewAction.REQUEST_CHANGES;
        }
        if (thresholds.medium() != null && counts.medium() > thresholds.medium()) {
            return PostReviewAction.REQUEST_CHANGES;
        }
        if (thresholds.low() != null && counts.low() > thresholds.low()) {
            return PostReviewAction.REQUEST_CHANGES;
        }
        return PostReviewAction.APPROVE;
    }

    /**
     * One event per persisted finding, carrying its stable reference. The documented fields are
     * preserved ({@code severity}, {@code category}, {@code title}, {@code file}, {@code line}) and
     * the {@code reference} is added next to them.
     */
    private void publishFindingEvents(Bot bot, FinalizedReview review, String owner, String repo,
                                      Long prNumber) {
        for (FinalizedReview.Finding finding : review.findings()) {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("reference", finding.reference());
            payload.put("severity", finding.severity().name().toLowerCase(Locale.ROOT));
            payload.put("category", finding.category());
            payload.put("title", finding.title());
            if (!finding.locations().isEmpty()) {
                FinalizedReview.Location first = finding.locations().getFirst();
                payload.put("file", first.path());
                payload.put("side", first.side().name());
                if (first.startLine() != null) {
                    payload.put("line", first.startLine());
                }
                if (first.endLine() != null) {
                    payload.put("endLine", first.endLine());
                }
            }
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("review", review.reference());
            data.put("finding", payload);
            eventHookPublisher.publish(EventHookEventType.AGENT_REVIEW_FINDING_DETECTED, bot, owner,
                    repo, prNumber, null, data);
        }
    }
}
