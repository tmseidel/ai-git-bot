package org.remus.giteabot.review.structured;

import org.junit.jupiter.api.Test;
import org.remus.giteabot.review.structured.entity.ReviewFinding;
import org.remus.giteabot.review.structured.model.AssessmentDraft;
import org.remus.giteabot.review.structured.model.CodeSuggestion;
import org.remus.giteabot.review.structured.model.FinalizedReview;
import org.remus.giteabot.review.structured.model.FindingDraft;
import org.remus.giteabot.review.structured.model.FollowUpProgress;
import org.remus.giteabot.review.structured.model.FollowUpScope;
import org.remus.giteabot.review.structured.model.LocationDraft;
import org.remus.giteabot.review.structured.model.PreviousReview;
import org.remus.giteabot.review.structured.model.ReviewConclusion;
import org.remus.giteabot.review.structured.model.ReviewDraftRequest;
import org.remus.giteabot.review.structured.model.ReviewSeverity;
import org.remus.giteabot.review.structured.model.ReviewSide;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Follow-up reviews against the real (H2) database: a review of a pull request that already has a
 * finalized review accounts for every finding of it (carried over or resolved), new findings below
 * blocker must point into the changes since then, and the links feed the resolved / persisting /
 * new figures exactly instead of through the matching heuristic.
 */
@SpringBootTest
@ActiveProfiles("test")
class FollowUpReviewContractTest {

    private static final String HEAD_1 = "1111111111111111111111111111111111111111";
    private static final String HEAD_2 = "2222222222222222222222222222222222222222";

    @Autowired private StructuredReviewService reviewService;
    @Autowired private ReviewRecordRepository reviewRepository;
    @Autowired private TransactionTemplate transactions;

    /** Lines 10-14 of {@code App.java} changed since the previous review. */
    private static final FollowUpScope SCOPE = new FollowUpScope(HEAD_1,
            Map.of("src/App.java", List.of(new FollowUpScope.LineRange(10, 14))));

    @Test
    void theFirstReviewOfAPullRequestIsNoFollowUp() {
        long first = createDraft(repo(), HEAD_1);

        assertThat(reviewService.startFollowUp(first)).isEmpty();
        assertThat(reviewService.findFollowUpProgress(first)).isEmpty();
    }

    @Test
    void aFollowUpAccountsForEveryPreviousFindingAndLinksThemExactly() {
        String repo = repo();
        String previous = finalizedReview(repo, List.of(
                finding("a", ReviewSeverity.MEDIUM, "Null input crashes", "src/App.java", 40),
                finding("b", ReviewSeverity.LOW, "Typo in log message", "src/Log.java", 3)));
        long followUp = createDraft(repo, HEAD_2);

        PreviousReview started = reviewService.startFollowUp(followUp).orElseThrow();
        assertThat(started.reference()).isEqualTo(previous);
        assertThat(started.headSha()).isEqualTo(HEAD_1);
        assertThat(started.findings()).extracting(PreviousReview.Finding::reference)
                .containsExactly(previous + "-F1", previous + "-F2");

        // Still present: carried over, even though line 40 did not change.
        reviewService.upsertFinding(followUp, null,
                finding("still", ReviewSeverity.MEDIUM, "Null input still crashes", "src/App.java", 40),
                previous.toLowerCase() + "-f1", SCOPE);
        // New and inside the changes.
        reviewService.upsertFinding(followUp, null,
                finding("new", ReviewSeverity.LOW, "Off-by-one in the new loop", "src/App.java", 12), null, SCOPE);

        assertThatThrownBy(() -> complete(followUp))
                .isInstanceOf(InvalidReviewContentException.class)
                .hasMessageContaining("Still open: " + previous + "-F2");
        assertThat(reviewService.findFollowUpProgress(followUp).orElseThrow().entries())
                .extracting(FollowUpProgress.Entry::status)
                .containsExactly(FollowUpProgress.Status.CARRIED_OVER, FollowUpProgress.Status.OPEN);

        reviewService.resolveFinding(followUp, previous + "-F2", "The message was corrected in Log.java.");
        FinalizedReview finalized = complete(followUp);

        assertThat(finalized.followUp().previousReference()).isEqualTo(previous);
        assertThat(finalized.followUp().resolved()).singleElement().satisfies(resolved -> {
            assertThat(resolved.reference()).isEqualTo(previous + "-F2");
            assertThat(resolved.reason()).isEqualTo("The message was corrected in Log.java.");
        });
        assertThat(finalized.findings()).extracting(FinalizedReview.Finding::reference)
                .containsExactly(previous + "-F1", finalized.reference() + "-F2");
        assertThat(finalized.findings()).extracting(FinalizedReview.Finding::carriedOver)
                .containsExactly(true, false);

        List<ReviewFinding> before = findings(previousId(repo, previous));
        List<ReviewFinding> after = findings(followUp);
        assertThat(after.get(0).getPreviousFindingId()).isEqualTo(before.get(0).getId());
        assertThat(after.get(0).getOriginFindingId()).isEqualTo(before.get(0).getOriginFindingId());
        assertThat(after.get(1).getPreviousFindingId()).isNull();
        assertThat(after.get(1).getOriginFindingId()).isEqualTo(after.get(1).getId());
    }

    @Test
    void aFindingKeepsItsFirstReferenceUntilItIsFixed() {
        String repo = repo();
        String first = finalizedReview(repo, List.of(
                finding("typo", ReviewSeverity.LOW, "Typo in log message", "src/Log.java", 3),
                finding("a", ReviewSeverity.MEDIUM, "Null input crashes", "src/App.java", 40)));
        long second = createDraft(repo, HEAD_2);
        reviewService.startFollowUp(second).orElseThrow();
        reviewService.resolveFinding(second, first + "-F1", "Corrected.");
        FindingDraft described = finding("still", ReviewSeverity.BLOCKER, "Null still crashes", "src/App.java", 41);
        assertThat(reviewService.upsertFinding(second, null, described, first + "-F2", SCOPE).reference())
                .isEqualTo(first + "-F2");
        FinalizedReview finalizedSecond = complete(second);

        assertThat(finalizedSecond.findings()).singleElement().satisfies(finding -> {
            assertThat(finding.reference()).isEqualTo(first + "-F2");
            assertThat(finding.carriedOver()).isTrue();
            assertThat(finding.title()).isEqualTo("Null still crashes");
        });
        assertThat(StructuredReviewService.hash(finalizedSecond)).isEqualTo(finalizedSecond.contentHash());

        long third = createDraft(repo, HEAD_2);
        assertThat(reviewService.startFollowUp(third).orElseThrow().findings())
                .extracting(PreviousReview.Finding::reference).containsExactly(first + "-F2");
        reviewService.resolveFinding(third, first + "-F2", "Null is handled now.");
        assertThat(complete(third).followUp().resolved()).extracting(FinalizedReview.Resolved::reference)
                .containsExactly(first + "-F2");
    }

    @Test
    void aCarriedOverFindingKnowsItsCommentAcrossAReviewThatPostedNone() {
        String repo = repo();
        FindingDraft draft = finding("a", ReviewSeverity.MEDIUM, "Null input crashes", "src/App.java", 40);
        String first = finalizedReview(repo, List.of(draft));
        reviewService.markPostedInline(first, List.of(first + "-F1"));

        followUp(repo, draft, first + "-F1");
        String third = followUp(repo, draft, first + "-F1");

        assertThat(reviewService.findPostedInline(third)).containsExactly(first + "-F1");
        assertThat(reviewService.findInlineOfResolved(third)).isEmpty();

        long fourth = createDraft(repo, HEAD_2);
        reviewService.startFollowUp(fourth).orElseThrow();
        reviewService.resolveFinding(fourth, first + "-F1", "Null is handled now.");

        assertThat(reviewService.findInlineOfResolved(complete(fourth).reference()))
                .containsExactly(first + "-F1");
    }

    @Test
    void aCarriedOverFindingFirstPostedByALaterReviewIsKnownUnderItsFirstReference() {
        String repo = repo();
        FindingDraft draft = finding("a", ReviewSeverity.MEDIUM, "Null input crashes", "src/App.java", 40);
        String first = finalizedReview(repo, List.of(draft));
        String second = followUp(repo, draft, first + "-F1");

        assertThat(reviewService.findPostedInline(second)).isEmpty();
        reviewService.markPostedInline(second, List.of(first + "-F1"));

        assertThat(reviewService.findPostedInline(second)).containsExactly(first + "-F1");
    }

    @Test
    void aFindingFromBeforeReferencesWereKeptKeepsTheOneItWasPublishedWith() {
        String repo = repo();
        FindingDraft draft = finding("a", ReviewSeverity.MEDIUM, "Null input crashes", "src/App.java", 40);
        String first = finalizedReview(repo, List.of(draft));
        String second = followUp(repo, draft, first + "-F1");
        long secondId = previousId(repo, second);
        transactions.executeWithoutResult(status -> reviewRepository.findById(secondId).orElseThrow()
                .getFindings().getFirst().setFirstReference(null));

        String third = followUp(repo, draft, second + "-F1");

        assertThat(reviewService.findFinalizedByReference(third).orElseThrow().findings())
                .extracting(FinalizedReview.Finding::reference).containsExactly(second + "-F1");
    }

    @Test
    void aReviewThatIsNoFollowUpFindsTheCommentOfTheMatchingEarlierFinding() {
        String repo = repo();
        FindingDraft draft = finding("a", ReviewSeverity.MEDIUM, "Null input crashes", "src/App.java", 40);
        String first = finalizedReview(repo, List.of(draft));
        reviewService.markPostedInline(first, List.of(first + "-F1"));

        String second = finalizedReview(repo, List.of(draft,
                finding("b", ReviewSeverity.LOW, "Typo", "src/Other.java", 3)));

        FinalizedReview finalized = reviewService.findFinalizedByReference(second).orElseThrow();
        assertThat(finalized.findings()).extracting(FinalizedReview.Finding::reference)
                .containsExactly(first + "-F1", second + "-F2");
        assertThat(StructuredReviewService.hash(finalized)).isEqualTo(finalized.contentHash());
        assertThat(reviewService.findPostedInline(second)).containsExactly(first + "-F1");
    }

    private String followUp(String repo, FindingDraft draft, String continues) {
        long review = createDraft(repo, HEAD_2);
        reviewService.startFollowUp(review).orElseThrow();
        reviewService.upsertFinding(review, null, draft, continues, SCOPE);
        return complete(review).reference();
    }

    @Test
    void aSuggestedChangeIsStoredUntilACorrectionLeavesItOut() {
        CodeSuggestion deletion = new CodeSuggestion("src/App.java", 12, 13,
                "    first();\n    second();", "");
        FindingDraft plain = finding("a", ReviewSeverity.LOW, "Dead code", "src/App.java", 12);
        long review = createDraft(repo(), HEAD_1);
        reviewService.upsertFinding(review, null, new FindingDraft(plain.clientKey(), plain.severity(),
                plain.category(), plain.title(), plain.explanation(), plain.impact(), plain.recommendation(),
                plain.locations(), deletion));
        reviewService.upsertFinding(review, null, finding("b", ReviewSeverity.LOW, "Typo", "src/App.java", 14));
        FinalizedReview finalized = complete(review);

        assertThat(finalized.findings()).extracting(FinalizedReview.Finding::suggestion)
                .containsExactly(deletion, null);
        assertThat(StructuredReviewService.hash(finalized)).isEqualTo(finalized.contentHash());
        assertThat(reviewService.findPostedInline(finalized.reference())).isEmpty();
        reviewService.markPostedInline(finalized.reference(), List.of(finalized.reference() + "-F1"));
        assertThat(reviewService.findPostedInline(finalized.reference()))
                .containsExactly(finalized.reference() + "-F1");

        long corrected = createDraft(repo(), HEAD_1);
        reviewService.upsertFinding(corrected, null, new FindingDraft(plain.clientKey(), plain.severity(),
                plain.category(), plain.title(), plain.explanation(), plain.impact(), plain.recommendation(),
                plain.locations(), deletion));
        reviewService.upsertFinding(corrected, 1, plain);
        assertThat(complete(corrected).findings()).singleElement()
                .extracting(FinalizedReview.Finding::suggestion).isNull();
    }

    @Test
    void newFindingsBelowBlockerMustPointIntoTheChangesSinceThePreviousReview() {
        String repo = repo();
        finalizedReview(repo, List.of());
        long followUp = createDraft(repo, HEAD_2);
        reviewService.startFollowUp(followUp);

        assertThatThrownBy(() -> reviewService.upsertFinding(followUp, null,
                finding("old-medium", ReviewSeverity.MEDIUM, "Old problem", "src/App.java", 40), null, SCOPE))
                .isInstanceOf(InvalidReviewContentException.class)
                .hasMessageContaining("changed since the previous review");
        assertThatThrownBy(() -> reviewService.upsertFinding(followUp, null,
                finding("other-file", ReviewSeverity.LOW, "Old problem", "src/Other.java", 12), null, SCOPE))
                .isInstanceOf(InvalidReviewContentException.class);

        reviewService.upsertFinding(followUp, null,
                finding("old-blocker", ReviewSeverity.BLOCKER, "Old but critical", "src/Other.java", 99), null, SCOPE);
        reviewService.upsertFinding(followUp, null,
                finding("near", ReviewSeverity.MEDIUM, "Next to the change", "src/App.java", 16), null, SCOPE);
        assertThat(reviewService.findDraft(followUp).orElseThrow().findings()).hasSize(2);
    }

    @Test
    void aPreviousFindingIsCarriedOverOrResolvedNeverBoth() {
        String repo = repo();
        String previous = finalizedReview(repo, List.of(
                finding("a", ReviewSeverity.MEDIUM, "Null input crashes", "src/App.java", 40)));
        long followUp = createDraft(repo, HEAD_2);
        reviewService.startFollowUp(followUp);

        reviewService.resolveFinding(followUp, previous + "-F1", "Fixed.");
        reviewService.upsertFinding(followUp, null,
                finding("still", ReviewSeverity.MEDIUM, "Null input still crashes", "src/App.java", 40),
                previous + "-F1", SCOPE);
        assertThat(reviewService.findFollowUpProgress(followUp).orElseThrow().entries())
                .extracting(FollowUpProgress.Entry::status).containsExactly(FollowUpProgress.Status.CARRIED_OVER);

        assertThatThrownBy(() -> reviewService.resolveFinding(followUp, previous + "-F1", "Fixed after all."))
                .isInstanceOf(InvalidReviewContentException.class)
                .hasMessageContaining("is carried over by finding");
        assertThatThrownBy(() -> reviewService.upsertFinding(followUp, null,
                finding("twice", ReviewSeverity.MEDIUM, "Same again", "src/App.java", 40), previous + "-F1", SCOPE))
                .isInstanceOf(InvalidReviewContentException.class)
                .hasMessageContaining("is already carried over");
        assertThatThrownBy(() -> reviewService.resolveFinding(followUp, "O999999-F1", "Fixed."))
                .isInstanceOf(InvalidReviewContentException.class)
                .hasMessageContaining("is not a finding of the previous review " + previous);
    }

    @Test
    void aFirstReviewCannotCarryOverOrResolveAnything() {
        long first = createDraft(repo(), HEAD_1);
        reviewService.startFollowUp(first);

        assertThatThrownBy(() -> reviewService.upsertFinding(first, null,
                finding("a", ReviewSeverity.LOW, "Something", "src/App.java", 1), "O1-F1", null))
                .isInstanceOf(InvalidReviewContentException.class)
                .hasMessageContaining("not a follow-up");
        assertThatThrownBy(() -> reviewService.resolveFinding(first, "O1-F1", "Fixed."))
                .isInstanceOf(InvalidReviewContentException.class)
                .hasMessageContaining("not a follow-up");
        // Not a follow-up: new findings are not bound to a scope.
        reviewService.upsertFinding(first, null,
                finding("b", ReviewSeverity.LOW, "Anywhere", "src/Elsewhere.java", 400), null, SCOPE);
    }

    @Test
    void theContentHashCoversWhatTheFollowUpCarriedOverAndResolved() {
        String repo = repo();
        String previous = finalizedReview(repo, List.of(
                finding("a", ReviewSeverity.MEDIUM, "Null input crashes", "src/App.java", 40)));
        long withReason = createDraft(repo, HEAD_2);
        reviewService.startFollowUp(withReason);
        reviewService.resolveFinding(withReason, previous + "-F1", "Fixed by the guard.");
        FinalizedReview resolved = complete(withReason);

        FinalizedReview changedReason = new FinalizedReview(resolved.reference(), resolved.assessmentReference(),
                resolved.conclusion(), resolved.summary(), resolved.reviewedAreas(), resolved.limitations(),
                resolved.coverageNote(), resolved.counts(), resolved.findings(), resolved.contentHash(),
                new FinalizedReview.FollowUp(previous, List.of(new FinalizedReview.Resolved(previous + "-F1",
                        ReviewSeverity.MEDIUM, "Null input crashes", "Another reason."))));
        assertThat(StructuredReviewService.hash(resolved)).isEqualTo(resolved.contentHash());
        assertThat(StructuredReviewService.hash(changedReason)).isNotEqualTo(resolved.contentHash());
    }

    // ------------------------------------------------------------------ fixtures

    private static String repo() {
        return "web-" + UUID.randomUUID();
    }

    private long createDraft(String repo, String headSha) {
        return reviewService.createDraft(new ReviewDraftRequest(1L, 2L, "acme", repo, null, 7L, null,
                UUID.randomUUID().toString(), null, headSha, null, null, null, null, null)).reviewId();
    }

    private String finalizedReview(String repo, List<FindingDraft> findings) {
        long reviewId = createDraft(repo, HEAD_1);
        findings.forEach(finding -> reviewService.upsertFinding(reviewId, null, finding));
        complete(reviewId);
        return reviewService.findDraft(reviewId).orElseThrow().outputReference();
    }

    private FinalizedReview complete(long reviewId) {
        int revision = reviewService.findDraft(reviewId).orElseThrow().draftRevision();
        int active = reviewService.findDraft(reviewId).orElseThrow().findings().size();
        reviewService.setAssessment(reviewId, revision, new AssessmentDraft("Summary.",
                active == 0 ? ReviewConclusion.NO_FINDINGS : ReviewConclusion.FINDINGS_PRESENT, null, null));
        int assessed = reviewService.findDraft(reviewId).orElseThrow().draftRevision();
        return reviewService.finalizeReview(reviewId, assessed, active);
    }

    private long previousId(String repo, String reference) {
        return transactions.execute(status -> reviewRepository.findAll().stream()
                .filter(record -> record.getOutput().getReference().equals(reference))
                .findFirst().orElseThrow().getId());
    }

    private List<ReviewFinding> findings(long reviewId) {
        return transactions.execute(status -> List.copyOf(reviewRepository.findById(reviewId).orElseThrow()
                .getFindings()));
    }

    private static FindingDraft finding(String key, ReviewSeverity severity, String title, String path, int line) {
        return new FindingDraft(key, severity, "correctness", title, "Explanation.", "Impact.", "Fix it.",
                List.of(new LocationDraft(path, ReviewSide.HEAD, line, line, "Evidence.")), null);
    }
}
