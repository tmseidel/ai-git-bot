package org.remus.giteabot.reviewquality;

import org.remus.giteabot.learning.feedback.model.FeedbackVerdict;
import org.remus.giteabot.review.structured.model.ReviewConclusion;
import org.remus.giteabot.review.structured.model.ReviewSeverity;
import org.remus.giteabot.review.structured.model.ReviewState;
import org.remus.giteabot.reviewquality.entity.ReviewQualitySettings;
import org.remus.giteabot.reviewquality.model.ReviewQualityFacts.DataSince;
import org.remus.giteabot.reviewquality.model.ReviewQualityFacts.Dataset;
import org.remus.giteabot.reviewquality.model.ReviewQualityFacts.FeedbackFact;
import org.remus.giteabot.reviewquality.model.ReviewQualityFacts.FindingFact;
import org.remus.giteabot.reviewquality.model.ReviewQualityFacts.OutcomeFact;
import org.remus.giteabot.reviewquality.model.ReviewQualityFacts.PrKey;
import org.remus.giteabot.reviewquality.model.ReviewQualityFacts.ReviewFact;
import org.remus.giteabot.reviewquality.model.ReviewQualityFacts.RunUsage;
import org.remus.giteabot.reviewquality.model.ReviewQualityFilterForm.Window;
import org.remus.giteabot.reviewquality.model.ReviewQualityViews.Kpi;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Plain facts for the Review quality calculations: reviews, findings, feedback and runs are added
 * one by one, and {@link #figures()} indexes them for a fixed period and comparison period. Texts
 * resolve to their key and arguments, so assertions read the message key.
 */
class ReviewQualityFixture {

    static final Instant NOW = Instant.parse("2026-11-26T12:00:00Z");
    static final Window WINDOW = new Window(Instant.parse("2026-09-04T00:00:00Z"), Instant.parse("2026-11-27T00:00:00Z"));
    static final Window BEFORE = new Window(Instant.parse("2026-06-12T00:00:00Z"), WINDOW.from());

    final List<ReviewFact> reviews = new ArrayList<>();
    final List<FindingFact> findings = new ArrayList<>();
    final List<FeedbackFact> feedback = new ArrayList<>();
    final Map<PrKey, OutcomeFact> outcomes = new HashMap<>();
    final List<RunUsage> runs = new ArrayList<>();
    int minSample = 1;
    private long nextId = 1;
    private final Set<ReviewSeverity> severities = EnumSet.allOf(ReviewSeverity.class);

    ReviewQualityFigures figures() {
        return figures(new ReviewQualitySettings());
    }

    ReviewQualityFigures figures(ReviewQualitySettings settings) {
        Map<PrKey, Instant> firsts = new HashMap<>();
        for (ReviewFact review : reviews) {
            if (review.finalized()) {
                firsts.merge(review.pr(), review.createdAt(), (a, b) -> a.isBefore(b) ? a : b);
            }
        }
        Dataset data = new Dataset(reviews, firsts, findings, feedback, outcomes, runs, Map.of(1L, "bot"),
                new DataSince(null, null, null, null, null));
        return new ReviewQualityFigures(new ReviewQualityFigures.Inputs(data, WINDOW, BEFORE, severities,
                false, minSample, settings, NOW), (key, args) -> key + Arrays.toString(args)
                .replace(", ", ","), Locale.ROOT);
    }

    ReviewFact review(String repo, long pr, String at, boolean finalized, String author) {
        long id = nextId++;
        ReviewFact review = new ReviewFact(id, 1000 + id, "O" + id, 1L, 7L, "acme", repo, pr, author, "title", null,
                finalized ? ReviewState.FINALIZED : ReviewState.FAILED, Instant.parse(at),
                finalized ? ReviewConclusion.FINDINGS_PRESENT : null, null, null, null, true);
        reviews.add(review);
        return review;
    }

    static ReviewFact copy(ReviewFact r, boolean fingerprinted) {
        return new ReviewFact(r.reviewId(), r.outputId(), r.reference(), r.botId(), r.integrationId(), r.owner(),
                r.repo(), r.prNumber(), r.author(), r.title(), r.runId(), r.state(), r.createdAt(), r.conclusion(),
                r.diffFiles(), r.diffAdditions(), r.diffDeletions(), fingerprinted);
    }

    FindingFact finding(ReviewFact review, ReviewSeverity severity, String category, Long origin) {
        return finding(review, severity, category, origin, "src/A.java");
    }

    FindingFact finding(ReviewFact review, ReviewSeverity severity, String category, Long origin, String path) {
        long id = nextId++;
        FindingFact finding = new FindingFact(id, review.reviewId(), severity, category, origin, path);
        findings.add(finding);
        return finding;
    }

    void verdict(ReviewFact review, FindingFact finding, FeedbackVerdict verdict) {
        feedback.add(new FeedbackFact(review.outputId(), finding.id(), verdict,
                review.createdAt().plus(1, ChronoUnit.HOURS)));
    }

    static Kpi kpi(List<Kpi> kpis, String label) {
        return kpis.stream().filter(k -> k.labelKey().equals(label)).findFirst().orElseThrow();
    }

    static String value(List<Kpi> kpis, String label) {
        return kpi(kpis, label).value();
    }
}
