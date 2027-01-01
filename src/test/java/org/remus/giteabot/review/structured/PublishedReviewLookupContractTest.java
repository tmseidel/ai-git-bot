package org.remus.giteabot.review.structured;

import org.junit.jupiter.api.Test;
import org.remus.giteabot.review.structured.model.AssessmentDraft;
import org.remus.giteabot.review.structured.model.FindingDraft;
import org.remus.giteabot.review.structured.model.FindingHandle;
import org.remus.giteabot.review.structured.model.LocationDraft;
import org.remus.giteabot.review.structured.model.PublishedFinding;
import org.remus.giteabot.review.structured.model.ReviewConclusion;
import org.remus.giteabot.review.structured.model.ReviewDraftRequest;
import org.remus.giteabot.review.structured.model.ReviewSeverity;
import org.remus.giteabot.review.structured.model.ReviewSide;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The lookup is how a follow-up resolves what a user cites. These tests pin the three answers it
 * gives — the index, one target, and a text search — and the boundaries: only finalized reviews, only
 * active findings, only this pull request.
 */
@SpringBootTest
@ActiveProfiles("test")
class PublishedReviewLookupContractTest {

    @Autowired private PublishedReviewLookup lookup;
    @Autowired private StructuredReviewService reviewService;

    @Test
    void listsThePublishedReviewsWithTheirFindingReferences() {
        String repo = "web-" + UUID.randomUUID();
        String reference = finalizedReview(repo, "Stray title edit", "README.md");

        String listed = lookup.list(1L, 2L, "acme", repo, 1L);

        assertTrue(listed.contains("Review " + reference));
        assertTrue(listed.contains("- " + reference + "-F1 · MEDIUM · Stray title edit"));
        assertTrue(listed.contains("0 blocker, 1 medium, 0 low"));
        assertTrue(listed.contains("O<number>"));
    }

    @Test
    void readsOneTargetInFull() {
        String repo = "web-" + UUID.randomUUID();
        String reference = finalizedReview(repo, "Stray title edit", "README.md");

        String finding = lookup.byReference(1L, 2L, "acme", repo, 1L, reference + "-F1");
        assertTrue(finding.contains(reference + "-F1 · MEDIUM · Stray title edit"));
        assertTrue(finding.contains("Why: The title line gains scratch text."));
        assertTrue(finding.contains("Impact: The README ships broken."));
        assertTrue(finding.contains("Recommendation: Restore the title."));
        assertTrue(finding.contains("At: README.md:1 (HEAD)"));

        String review = lookup.byReference(1L, 2L, "acme", repo, 1L, reference);
        assertTrue(review.contains("Review " + reference));
        assertTrue(review.contains("Assessment " + reference + "-A · FINDINGS_PRESENT"));

        String assessment = lookup.byReference(1L, 2L, "acme", repo, 1L, reference + "-A");
        assertTrue(assessment.contains("Assessment " + reference + "-A · FINDINGS_PRESENT"));
        assertTrue(assessment.contains("Small change with one stray edit."));
    }

    @Test
    void explainsWhatItCannotResolve() {
        String repo = "web-" + UUID.randomUUID();
        String reference = finalizedReview(repo, "Stray title edit", "README.md");

        assertTrue(lookup.byReference(1L, 2L, "acme", repo, 1L, "O999999")
                .contains("No review O999999 is available on this pull request"));
        assertTrue(lookup.byReference(1L, 2L, "acme", repo, 1L, reference + "-F9")
                .contains("is not part of review " + reference));
        assertTrue(lookup.byReference(1L, 2L, "acme", repo, 1L, "nonsense")
                .contains("is not a review reference"));
        assertTrue(lookup.byReference(1L, 2L, "acme", repo, 1L, reference)
                .contains(reference));
    }

    @Test
    void searchesPublishedFindingsByTextAndPath() {
        String repo = "web-" + UUID.randomUUID();
        String reference = finalizedReview(repo, "Stray title edit", "README.md");

        assertTrue(lookup.search(1L, 2L, "acme", repo, 1L, "title edit")
                .contains(reference + "-F1"));
        assertTrue(lookup.search(1L, 2L, "acme", repo, 1L, "readme.md")
                .contains(reference + "-F1"));
        assertTrue(lookup.search(1L, 2L, "acme", repo, 1L, "nothing-matches-this")
                .contains("No published finding matches"));
        assertTrue(lookup.search(1L, 2L, "acme", repo, 1L, "   ")
                .contains("Pass `query`"));
    }

    @Test
    void aWithdrawnFindingIsNotDescribedAsPartOfTheReview() {
        String repo = "web-" + UUID.randomUUID();
        long reviewId = createDraft(repo);
        FindingHandle withdrawn = reviewService.upsertFinding(reviewId, null,
                finding("f-1", "Retracted concern", "README.md"));
        reviewService.withdrawFinding(reviewId, withdrawn.ordinal(), withdrawn.revision(), "unfounded");
        reviewService.upsertFinding(reviewId, null, finding("f-2", "Kept concern", "style.css"));
        String reference = finalize(reviewId);

        assertFalse(lookup.list(1L, 2L, "acme", repo, 1L).contains("Retracted concern"));
        assertTrue(lookup.list(1L, 2L, "acme", repo, 1L).contains("Kept concern"));
        assertTrue(lookup.byReference(1L, 2L, "acme", repo, 1L, reference + "-F1")
                .contains("may have been withdrawn before publication"));
        assertTrue(lookup.byReference(1L, 2L, "acme", repo, 1L, reference + "-F2")
                .contains("Kept concern"));
    }

    @Test
    void draftsAndOtherScopesAreInvisible() {
        String repo = "web-" + UUID.randomUUID();
        long draft = createDraft(repo);
        reviewService.upsertFinding(draft, null, finding("f-1", "Draft concern", "README.md"));

        assertTrue(lookup.list(1L, 2L, "acme", repo, 1L)
                .contains("No agentic review has been published on this pull request yet"));
        assertTrue(lookup.list(1L, 2L, "acme", repo, 2L).contains("No agentic review"));
        assertTrue(lookup.list(1L, 2L, "other-org", repo, 1L).contains("No agentic review"));
        assertTrue(lookup.list(1L, 99L, "acme", repo, 1L).contains("No agentic review"));
    }

    @Test
    void resolvesOneActiveFindingForAFixFromAnyBotOfTheHostOnThisPullRequestOnly() {
        String repo = "web-" + UUID.randomUUID();
        long reviewId = createDraft(repo);
        FindingHandle withdrawn = reviewService.upsertFinding(reviewId, null,
                finding("f-1", "Retracted concern", "README.md"));
        reviewService.withdrawFinding(reviewId, withdrawn.ordinal(), withdrawn.revision(), "unfounded");
        reviewService.upsertFinding(reviewId, null, finding("f-2", "Kept concern", "style.css"));
        String reference = finalize(reviewId);
        // Published by bot 2 on integration 1; the fixing bot uses integration 17 on the same host.
        List<Long> host = List.of(17L, 1L);

        PublishedFinding found = lookup.finding(host, "ACME", repo, 1L, reference.toLowerCase() + "-f2")
                .orElseThrow();
        assertEquals(reference + "-F2", found.reference());
        assertEquals(ReviewSeverity.MEDIUM, found.severity());
        assertEquals("correctness", found.category());
        assertEquals("Kept concern", found.title());
        assertEquals("Restore the title.", found.recommendation());
        assertEquals(List.of(new PublishedFinding.Location("style.css", ReviewSide.HEAD, 1, 1, "Evidence.")),
                found.locations());

        assertTrue(lookup.finding(host, "acme", repo, 1L, reference + "-F1").isEmpty(), "withdrawn");
        assertTrue(lookup.finding(host, "acme", repo, 1L, reference + "-F9").isEmpty(), "unknown ordinal");
        assertTrue(lookup.finding(host, "acme", repo, 1L, reference).isEmpty(), "the review");
        assertTrue(lookup.finding(host, "acme", repo, 1L, reference + "-A").isEmpty(), "the assessment");
        assertTrue(lookup.finding(host, "acme", repo, 2L, reference + "-F2").isEmpty(), "other pull request");
        assertTrue(lookup.finding(host, "other-org", repo, 1L, reference + "-F2").isEmpty(), "other repository");
        assertTrue(lookup.finding(List.of(17L), "acme", repo, 1L, reference + "-F2").isEmpty(), "other host");
        assertTrue(lookup.finding(List.of(), "acme", repo, 1L, reference + "-F2").isEmpty(), "no host");
    }

    @Test
    void aCarriedOverFindingIsReadAsTheNewestReviewDescribesIt() {
        String repo = "web-" + UUID.randomUUID();
        String first = finalizedReview(repo, "Stray title edit", "README.md");
        long followUp = createDraft(repo);
        reviewService.startFollowUp(followUp).orElseThrow();
        reviewService.upsertFinding(followUp, null, finding("still", "Stray title moved", "INTRO.md"),
                first + "-F1", null);
        String second = finalize(followUp);

        PublishedFinding found = lookup.finding(List.of(1L), "acme", repo, 1L, first + "-F1").orElseThrow();
        assertEquals(first + "-F1", found.reference());
        assertEquals("Stray title moved", found.title());
        assertEquals("INTRO.md", found.locations().getFirst().path());
        assertTrue(lookup.byReference(1L, 2L, "acme", repo, 1L, first + "-F1")
                .contains(first + "-F1 · MEDIUM · Stray title moved"));
        assertFalse(lookup.list(1L, 2L, "acme", repo, 1L).contains(second + "-F"));
        assertEquals(2, lookup.search(1L, 2L, "acme", repo, 1L, "stray").split(first + "-F1", -1).length,
                "listed once");
    }

    @Test
    void aDraftReviewsFindingCannotBeResolvedForAFix() {
        String repo = "web-" + UUID.randomUUID();
        long draft = createDraft(repo);
        reviewService.upsertFinding(draft, null, finding("f-1", "Draft concern", "README.md"));
        String draftReference = reviewService.findDraft(draft).orElseThrow().outputReference();

        assertTrue(draftReference.matches("O[1-9][0-9]*"), draftReference);
        assertTrue(lookup.finding(List.of(1L), "acme", repo, 1L, draftReference + "-F1").isEmpty());
    }

    // ------------------------------------------------------------------ fixtures

    private long createDraft(String repo) {
        return reviewService.createDraft(new ReviewDraftRequest(1L, 2L, "acme", repo, null, 1L, null,
                UUID.randomUUID().toString(), null, null)).reviewId();
    }

    private String finalizedReview(String repo, String title, String path) {
        long reviewId = createDraft(repo);
        reviewService.upsertFinding(reviewId, null, finding("f-1", title, path));
        return finalize(reviewId);
    }

    private String finalize(long reviewId) {
        int revision = reviewService.findDraft(reviewId).orElseThrow().draftRevision();
        reviewService.setAssessment(reviewId, revision, new AssessmentDraft(
                "Small change with one stray edit.", ReviewConclusion.FINDINGS_PRESENT,
                "README and the theme switcher.", null));
        int assessed = reviewService.findDraft(reviewId).orElseThrow().draftRevision();
        reviewService.finalizeReview(reviewId, assessed, 1);
        return reviewService.findDraft(reviewId).orElseThrow().outputReference();
    }

    private static FindingDraft finding(String clientKey, String title, String path) {
        return new FindingDraft(clientKey, ReviewSeverity.MEDIUM, "correctness", title,
                "The title line gains scratch text.", "The README ships broken.", "Restore the title.",
                List.of(new LocationDraft(path, ReviewSide.HEAD, 1, 1, "Evidence.")), null);
    }
}
