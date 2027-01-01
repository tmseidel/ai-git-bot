package org.remus.giteabot.learning.feedback;

import org.junit.jupiter.api.Test;
import org.remus.giteabot.learning.feedback.entity.WorkflowFeedback;
import org.remus.giteabot.learning.feedback.model.FeedbackAcknowledgement;
import org.remus.giteabot.learning.feedback.model.FeedbackEventType;
import org.remus.giteabot.learning.feedback.model.FeedbackScope;
import org.remus.giteabot.learning.feedback.model.FeedbackSource;
import org.remus.giteabot.learning.feedback.model.FeedbackState;
import org.remus.giteabot.learning.feedback.model.FeedbackTarget;
import org.remus.giteabot.learning.feedback.model.FeedbackVerdict;
import org.remus.giteabot.review.structured.StructuredReviewService;
import org.remus.giteabot.review.structured.model.AssessmentDraft;
import org.remus.giteabot.review.structured.model.FindingDraft;
import org.remus.giteabot.review.structured.model.LocationDraft;
import org.remus.giteabot.review.structured.model.ReviewConclusion;
import org.remus.giteabot.review.structured.model.ReviewDraftRequest;
import org.remus.giteabot.review.structured.model.ReviewSeverity;
import org.remus.giteabot.review.structured.model.ReviewSide;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The persistence contract of feedback against the real (H2) database of the test profile: one
 * comment is one record, a correction supersedes instead of overwriting, and a guessed reference
 * outside the caller's scope never resolves.
 */
@SpringBootTest
@ActiveProfiles("test")
class WorkflowFeedbackContractTest {

    @Autowired private FeedbackService feedbackService;
    @Autowired private WorkflowFeedbackRepository feedbackRepository;
    @Autowired private StructuredReviewService reviewService;

    @Test
    void oneCommentProducesOneRecordAndADuplicateDeliveryReplaysIt() {
        String repo = "web-" + UUID.randomUUID();
        long reviewId = finalizedReview(repo);
        FeedbackScope scope = scope(repo);
        FeedbackSource source = source(repo, "777");

        FeedbackService.Recorded first = feedbackService.submit(scope, source,
                FeedbackTarget.output(referenceOf(reviewId)), FeedbackVerdict.USEFUL, "Looks right.",
                "alice");
        FeedbackService.Recorded replay = feedbackService.submit(scope, source,
                FeedbackTarget.output(referenceOf(reviewId)), FeedbackVerdict.USEFUL, "Looks right.",
                "alice");

        assertTrue(replay.duplicate(), "the same comment must not create a second record");
        assertEquals(first.reference(), replay.reference());
        assertEquals(1, feedbackRepository.findAll().stream()
                .filter(record -> record.getReference().equals(first.reference())).count());
    }

    @Test
    void everyCommandOfOneCommentIsItsOwnRecordAndIsReplayedOnRedelivery() {
        String repo = "web-" + UUID.randomUUID();
        long reviewId = finalizedReview(repo);
        FeedbackSource first = source(repo, "778");
        FeedbackSource second = source(repo, "778", 2);

        for (boolean redelivery : new boolean[]{false, true}) {
            assertEquals(redelivery, feedbackService.submit(scope(repo), first,
                    FeedbackTarget.output(referenceOf(reviewId)), FeedbackVerdict.USEFUL, "", "alice").duplicate());
            assertEquals(redelivery, feedbackService.submit(scope(repo), second,
                    FeedbackTarget.finding(referenceOf(reviewId), 1), FeedbackVerdict.INCORRECT, "", "alice")
                    .duplicate());
        }

        assertEquals(2, feedbackService.list(scope(repo), false, 20, null).rows().size());
    }

    @Test
    void aLaterCommentSupersedesTheActorsEarlierAssessment() {
        String repo = "web-" + UUID.randomUUID();
        long reviewId = finalizedReview(repo);
        FeedbackScope scope = scope(repo);

        FeedbackService.Recorded first = feedbackService.submit(scope, source(repo, "1"),
                FeedbackTarget.finding(referenceOf(reviewId), 1), FeedbackVerdict.INCORRECT,
                "Wrong.", "alice");
        FeedbackService.Recorded second = feedbackService.submit(scope, source(repo, "2"),
                FeedbackTarget.finding(referenceOf(reviewId), 1), FeedbackVerdict.USEFUL,
                "Actually correct.", "alice");

        WorkflowFeedback previous = feedbackRepository.findByReference(first.reference())
                .orElseThrow();
        assertEquals(FeedbackState.SUPERSEDED, previous.getState());
        assertEquals(second.reference(), previous.getSupersededBy());
        assertEquals(FeedbackState.EFFECTIVE,
                feedbackRepository.findByReference(second.reference()).orElseThrow().getState());
    }

    @Test
    void aReferenceOutsideTheCallersScopeIsUnknown() {
        String repo = "web-" + UUID.randomUUID();
        long reviewId = finalizedReview(repo);
        FeedbackScope foreign = new FeedbackScope(1L, 2L, "other-org", repo, 1L);

        assertThrows(FeedbackRejectedException.class, () -> feedbackService.submit(foreign,
                source(repo, "9"), FeedbackTarget.output(referenceOf(reviewId)),
                FeedbackVerdict.USEFUL, "", "alice"));
    }

    @Test
    void onlyTheAuthorMayRetract() {
        String repo = "web-" + UUID.randomUUID();
        long reviewId = finalizedReview(repo);
        FeedbackScope scope = scope(repo);
        FeedbackService.Recorded recorded = feedbackService.submit(scope, source(repo, "3"),
                FeedbackTarget.output(referenceOf(reviewId)), FeedbackVerdict.USEFUL, "", "alice");

        assertThrows(FeedbackRejectedException.class,
                () -> feedbackService.retract(scope, recorded.reference(), "mallory"));
        feedbackService.retract(scope, recorded.reference(), "alice");
        assertEquals(FeedbackState.RETRACTED,
                feedbackRepository.findByReference(recorded.reference()).orElseThrow().getState());
    }

    @Test
    void listingStaysInsideTheRequestedScope() {
        String repo = "web-" + UUID.randomUUID();
        long reviewId = finalizedReview(repo);
        feedbackService.submit(scope(repo), source(repo, "4"),
                FeedbackTarget.output(referenceOf(reviewId)), FeedbackVerdict.IRRELEVANT, "", "alice");

        assertEquals(1, feedbackService.list(scope(repo), true, 20, null).rows().size());
        assertEquals(1, feedbackService.list(scope(repo), false, 20, null).rows().size());
        assertTrue(feedbackService.list(new FeedbackScope(1L, 2L, "other-org", repo, 1L), true, 20,
                null).rows().isEmpty());
    }

    @Test
    void simultaneousDeliveriesOfOneCommentRecordOneAssessment() throws Exception {
        String repo = "web-" + UUID.randomUUID();
        long reviewId = finalizedReview(repo);
        FeedbackSource source = source(repo, "race");
        int deliveries = 6;
        ExecutorService pool =
                Executors.newFixedThreadPool(deliveries);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<FeedbackService.Recorded>> results =
                    new ArrayList<>();
            for (int i = 0; i < deliveries; i++) {
                results.add(pool.submit(() -> {
                    start.await();
                    return feedbackService.submit(scope(repo), source,
                            FeedbackTarget.output(referenceOf(reviewId)), FeedbackVerdict.USEFUL,
                            "Same comment.", "alice");
                }));
            }
            start.countDown();
            List<FeedbackService.Recorded> recorded = new ArrayList<>();
            for (var result : results) {
                recorded.add(result.get(30, TimeUnit.SECONDS));
            }

            assertEquals(1, recorded.stream().filter(r -> !r.duplicate()).count(),
                    "exactly one delivery creates the record");
            assertEquals(1, recorded.stream().map(FeedbackService.Recorded::reference).distinct().count());
            assertEquals(1, feedbackService.list(scope(repo), false, 20, null).rows().size());
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void conflictingActorsKeepTheirOwnAssessments() {
        String repo = "web-" + UUID.randomUUID();
        long reviewId = finalizedReview(repo);
        String finding = referenceOf(reviewId);

        feedbackService.submit(scope(repo), source(repo, "a"), FeedbackTarget.finding(finding, 1),
                FeedbackVerdict.USEFUL, "", "alice");
        feedbackService.submit(scope(repo), source(repo, "b"), FeedbackTarget.finding(finding, 1),
                FeedbackVerdict.INCORRECT, "", "bob");

        assertEquals(2, feedbackService.list(scope(repo), false, 20, null).rows().stream()
                .filter(row -> row.state() == FeedbackState.EFFECTIVE).count());
    }

    @Test
    void aLongRepositoryNameWithoutProviderIdIsStored() {
        String repo = "a-repository-whose-name-is-long-enough-to-overflow-" + UUID.randomUUID();
        long reviewId = finalizedReview(repo);
        FeedbackSource source = new FeedbackSource(1L, 2L, "acme", repo, null,
                FeedbackSource.SubjectKind.PR, 1L, "INLINE_COMMENT", "123456789012", 1);

        FeedbackService.Recorded recorded = feedbackService.submit(scope(repo), source,
                FeedbackTarget.output(referenceOf(reviewId)), FeedbackVerdict.USEFUL, "", "alice");

        assertTrue(feedbackService.submit(scope(repo), source,
                FeedbackTarget.output(referenceOf(reviewId)), FeedbackVerdict.USEFUL, "", "alice")
                .duplicate());
        assertEquals(recorded.reference(),
                feedbackRepository.findBySourceKey(source.sourceKey()).orElseThrow().getReference());
    }

    @Test
    void historyAndConfirmationsFollowTheRecord() {
        String repo = "web-" + UUID.randomUUID();
        long reviewId = finalizedReview(repo);
        FeedbackService.Recorded first = feedbackService.submit(scope(repo), source(repo, "h1"),
                FeedbackTarget.output(referenceOf(reviewId)), FeedbackVerdict.USEFUL, "", "alice");
        feedbackService.markAcknowledgement(first.acknowledgementEventId(),
                FeedbackAcknowledgement.FAILED);

        FeedbackService.Recorded replay = feedbackService.submit(scope(repo), source(repo, "h1"),
                FeedbackTarget.output(referenceOf(reviewId)), FeedbackVerdict.USEFUL, "", "alice");
        assertEquals(FeedbackAcknowledgement.FAILED, replay.acknowledgement());
        assertTrue(feedbackService.claimAcknowledgementRetry(replay.acknowledgementEventId()));
        assertFalse(feedbackService.claimAcknowledgementRetry(replay.acknowledgementEventId()), "a claimed retry cannot be claimed twice");

        FeedbackService.Recorded second = feedbackService.submit(scope(repo), source(repo, "h2"),
                FeedbackTarget.output(referenceOf(reviewId)), FeedbackVerdict.INCORRECT, "", "alice");
        feedbackService.retract(scope(repo), second.reference(), "alice");

        assertEquals(List.of(FeedbackEventType.SUBMITTED, FeedbackEventType.SUPERSEDED),
                feedbackService.show(scope(repo), first.reference()).orElseThrow().history().stream()
                        .map(FeedbackService.HistoryEntry::type).toList());
        assertEquals(List.of(FeedbackEventType.SUBMITTED, FeedbackEventType.RETRACTED),
                feedbackService.show(scope(repo), second.reference()).orElseThrow().history().stream()
                        .map(FeedbackService.HistoryEntry::type).toList());
    }

    // ------------------------------------------------------------------ fixtures

    private long finalizedReview(String repo) {
        var handle = reviewService.createDraft(
                new ReviewDraftRequest(1L, 2L, "acme", repo, null,
                        1L, null, UUID.randomUUID().toString(), null, null));
        reviewService.upsertFinding(handle.reviewId(), null,
                new FindingDraft("auth", 
                        ReviewSeverity.MEDIUM, "authorization",
                        "Title", "Explanation.", "Impact.", "Recommendation.",
                        List.of(new LocationDraft(
                                "src/Foo.java", ReviewSide.HEAD,
                                1, 2, "Evidence.")), null));
        reviewService.setAssessment(handle.reviewId(), 1,
                new AssessmentDraft("Summary.",
                        ReviewConclusion.FINDINGS_PRESENT,
                        "Correctness.", null));
        reviewService.finalizeReview(handle.reviewId(), 2, 1);
        return handle.reviewId();
    }

    private String referenceOf(long reviewId) {
        return reviewService.findDraft(reviewId).orElseThrow().outputReference();
    }

    private static FeedbackScope scope(String repo) {
        return new FeedbackScope(1L, 2L, "acme", repo, 1L);
    }

    private static FeedbackSource source(String repo, String commentId) {
        return source(repo, commentId, 1);
    }

    private static FeedbackSource source(String repo, String commentId, int commandPosition) {
        return new FeedbackSource(1L, 2L, "acme", repo, "repo-1",
                FeedbackSource.SubjectKind.PR, 1L, "PR_COMMENT", commentId, commandPosition);
    }
}
