package org.remus.giteabot.reviewquality;

import org.junit.jupiter.api.Test;
import org.remus.giteabot.learning.feedback.model.FeedbackVerdict;
import org.remus.giteabot.review.structured.model.ReviewSeverity;
import org.remus.giteabot.reviewquality.ReviewQualityLoader.ActiveLesson;
import org.remus.giteabot.reviewquality.model.ReviewQualityFacts.FindingFact;
import org.remus.giteabot.reviewquality.model.ReviewQualityFacts.ReviewFact;
import org.remus.giteabot.reviewquality.model.ReviewQualityViews;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** The lesson rows of the Accuracy tab. */
class AccuracyTabTest {

    private final ReviewQualityFixture facts = new ReviewQualityFixture();

    @Test
    void lessonsCompareIncorrectFeedbackBeforeAndAfterActivationInTheirScope() {
        Instant activated = Instant.parse("2026-11-01T00:00:00Z");
        ReviewFact before = facts.review("web", 1, "2026-10-20T10:00:00Z", true, "alex");
        FindingFact inScope = facts.finding(before, ReviewSeverity.MEDIUM, "security", null, "src/main/A.java");
        FindingFact outOfScope = facts.finding(before, ReviewSeverity.MEDIUM, "security", null, "docs/A.md");
        facts.verdict(before, inScope, FeedbackVerdict.INCORRECT);
        facts.verdict(before, outOfScope, FeedbackVerdict.INCORRECT);
        ReviewFact after = facts.review("web", 2, "2026-11-10T10:00:00Z", true, "alex");
        FindingFact later = facts.finding(after, ReviewSeverity.MEDIUM, "security", null, "src/main/B.java");
        facts.verdict(after, later, FeedbackVerdict.USEFUL);
        ActiveLesson lesson = new ActiveLesson(5, "L5", 1L, "acme", "web", 50, 1, "security",
                List.of("src/**"), activated, false, 3);

        ReviewQualityViews.LessonRow row = new AccuracyTab(facts.figures()).view(List.of(lesson), 0, 20, category -> "")
                .lessons().rows().getFirst();
        assertThat(row.incorrectBefore().counts()).isEqualTo("1 / 1");
        assertThat(row.incorrectAfter().counts()).isEqualTo("0 / 1");
        assertThat(row.findingsBefore()).isEqualTo("1.0");
        assertThat(row.usage()).isEqualTo(3);
    }
}
