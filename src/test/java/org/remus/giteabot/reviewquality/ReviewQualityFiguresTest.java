package org.remus.giteabot.reviewquality;

import org.junit.jupiter.api.Test;
import org.remus.giteabot.learning.feedback.model.FeedbackVerdict;
import org.remus.giteabot.review.structured.model.ReviewSeverity;
import org.remus.giteabot.reviewquality.model.ReviewQualityFacts.FindingFact;
import org.remus.giteabot.reviewquality.model.ReviewQualityFacts.ReviewFact;
import org.remus.giteabot.reviewquality.model.ReviewQualityFacts.RunUsage;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.remus.giteabot.reviewquality.ReviewQualityFixture.WINDOW;

/**
 * The counting rules every Review quality tab shares: resolved / persisting / new from finding chains,
 * the minimum sample, precision and coverage, and cost.
 */
class ReviewQualityFiguresTest {

    private final ReviewQualityFixture facts = new ReviewQualityFixture();

    @Test
    void findingChainsTellResolvedPersistingAndNewApart() {
        ReviewFact first = facts.review("web", 1, "2026-11-02T10:00:00Z", true, "alex");
        FindingFact kept = facts.finding(first, ReviewSeverity.MEDIUM, "correctness", null);
        facts.finding(first, ReviewSeverity.BLOCKER, "security", null);
        ReviewFact second = facts.review("web", 1, "2026-11-03T10:00:00Z", true, "alex");
        facts.finding(second, ReviewSeverity.MEDIUM, "correctness", kept.id());
        facts.finding(second, ReviewSeverity.LOW, "style", null);

        ReviewQualityFigures.PrStats stats = facts.figures().prs(WINDOW).getFirst();
        assertThat(stats.resolved()).isEqualTo(1);
        assertThat(stats.persisting()).isEqualTo(1);
        assertThat(stats.added()).isEqualTo(1);
        assertThat(stats.roundsToClean()).isEqualTo(2);
    }

    @Test
    void reviewsFinalizedBeforeMatchingExistedAreNotJudged() {
        ReviewFact first = facts.review("web", 1, "2026-11-02T10:00:00Z", true, "alex");
        facts.finding(first, ReviewSeverity.MEDIUM, "correctness", null);
        facts.reviews.add(ReviewQualityFixture.copy(facts.review("web", 1, "2026-11-03T10:00:00Z", true, "alex"), false));
        facts.reviews.remove(facts.reviews.size() - 2);

        ReviewQualityFigures.PrStats stats = facts.figures().prs(WINDOW).getFirst();
        assertThat(stats.rounds()).isEqualTo(2);
        assertThat(stats.resolved()).isNull();
    }

    @Test
    void aRateBelowTheMinimumSampleIsADash() {
        facts.minSample = 3;
        ReviewFact first = facts.review("web", 1, "2026-11-02T10:00:00Z", true, "alex");
        FindingFact a = facts.finding(first, ReviewSeverity.MEDIUM, "correctness", null);
        FindingFact b = facts.finding(first, ReviewSeverity.MEDIUM, "correctness", null);
        facts.verdict(first, a, FeedbackVerdict.USEFUL);
        facts.verdict(first, b, FeedbackVerdict.INCORRECT);
        ReviewQualityFigures figures = facts.figures();
        assertThat(figures.precision(facts.findings).text()).isEqualTo("–");
        assertThat(figures.precision(facts.findings).counts()).isEqualTo("1 / 2");
        facts.minSample = 2;
        assertThat(facts.figures().precision(facts.findings).text()).isEqualTo("50%");
    }

    @Test
    void needsImprovementIsFeedbackButNotPartOfPrecision() {
        ReviewFact first = facts.review("web", 1, "2026-11-02T10:00:00Z", true, "alex");
        FindingFact a = facts.finding(first, ReviewSeverity.MEDIUM, "correctness", null);
        FindingFact b = facts.finding(first, ReviewSeverity.LOW, "style", null);
        facts.verdict(first, a, FeedbackVerdict.USEFUL);
        facts.verdict(first, b, FeedbackVerdict.NEEDS_IMPROVEMENT);
        ReviewQualityFigures figures = facts.figures();
        assertThat(figures.precision(facts.findings).counts()).isEqualTo("1 / 1");
        assertThat(figures.coverage(facts.findings).counts()).isEqualTo("2 / 2");
    }

    @Test
    void costIsTheStoredCostAndUnpricedUsageStaysInTokens() {
        RunUsage priced = new RunUsage(1, 1L, "acme", "web", 1L, Instant.parse("2026-11-02T10:00:00Z"),
                4.5, 1_100_000, 0);
        RunUsage partly = new RunUsage(2, 1L, "acme", "web", 1L, Instant.parse("2026-11-02T10:00:00Z"),
                0.25, 50_000, 12_000);

        ReviewQualityFigures figures = facts.figures();
        assertThat(figures.cost(priced)).isEqualTo(new ReviewQualityFigures.Cost(4.5, 1_100_000, 0));
        assertThat(figures.cost(partly).unpricedTokens()).isEqualTo(12_000);
        assertThat(figures.cost(partly).tokens()).isEqualTo(62_000);
    }
}
