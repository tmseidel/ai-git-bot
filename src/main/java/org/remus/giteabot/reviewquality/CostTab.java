package org.remus.giteabot.reviewquality;

import org.remus.giteabot.learning.feedback.model.FeedbackVerdict;
import org.remus.giteabot.review.structured.model.ReviewSeverity;
import org.remus.giteabot.reviewquality.ReviewQualityFigures.Cost;
import org.remus.giteabot.reviewquality.ReviewQualityFigures.Inputs;
import org.remus.giteabot.reviewquality.ReviewQualityFigures.PrStats;
import org.remus.giteabot.reviewquality.ReviewQualityFigures.Texts;
import org.remus.giteabot.reviewquality.entity.ReviewQualitySettings;
import org.remus.giteabot.reviewquality.model.ReviewQualityFacts.FeedbackFact;
import org.remus.giteabot.reviewquality.model.ReviewQualityFacts.FindingFact;
import org.remus.giteabot.reviewquality.model.ReviewQualityFacts.ReviewFact;
import org.remus.giteabot.reviewquality.model.ReviewQualityFacts.RunUsage;
import org.remus.giteabot.reviewquality.model.ReviewQualityViews.CostView;
import org.remus.giteabot.reviewquality.model.ReviewQualityViews.Kpi;
import org.remus.giteabot.reviewquality.model.ReviewQualityViews.Since;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

import static org.remus.giteabot.reviewquality.ReviewQualityCharts.LOW_COLOR;
import static org.remus.giteabot.reviewquality.ReviewQualityCharts.OK_COLOR;
import static org.remus.giteabot.reviewquality.ReviewQualityCharts.chart;
import static org.remus.giteabot.reviewquality.ReviewQualityCharts.round;
import static org.remus.giteabot.reviewquality.ReviewQualityCharts.series;

/**
 * The "Cost and return" tab: what the AI usage cost, split into reviews and follow-ups, against the
 * time the accepted findings saved under the configured assumptions.
 */
final class CostTab {

    private final ReviewQualityFigures figures;
    private final Inputs in;
    private final Texts texts;
    private final ReviewQualityFormats fmt;

    CostTab(ReviewQualityFigures figures) {
        this.figures = figures;
        this.in = figures.inputs();
        this.texts = figures.texts();
        this.fmt = figures.fmt();
    }

    CostView view() {
        ReviewQualitySettings settings = in.settings();
        List<PrStats> prs = figures.prs(in.window());
        List<RunUsage> runs = figures.runsIn(in.window());
        Set<Long> reviewRuns = in.data().reviews().stream().map(ReviewFact::runId).filter(Objects::nonNull)
                .collect(Collectors.toSet());
        Cost total = figures.total(runs);
        boolean money = ReviewQualityFigures.money(total);
        Cost reviewsCost = Cost.NONE;
        Cost followUps = Cost.NONE;
        List<Instant> buckets = figures.buckets(in.window());
        double[] costPerBucket = new double[buckets.size()];
        for (RunUsage run : runs) {
            Cost cost = figures.cost(run);
            if (reviewRuns.contains(run.runId())) {
                reviewsCost = reviewsCost.plus(cost);
            } else {
                followUps = followUps.plus(cost);
            }
            int bucket = figures.bucketIndex(buckets, run.startedAt());
            if (bucket >= 0) {
                costPerBucket[bucket] += money ? cost.money() : cost.tokens();
            }
        }

        long[] accepted = new long[3];
        long incorrect = 0;
        double[] valuePerBucket = new double[buckets.size()];
        for (PrStats stats : prs) {
            int bucket = figures.bucketIndex(buckets, stats.firstReview().createdAt());
            Map<Long, FindingFact> chains = new LinkedHashMap<>();
            Map<Long, List<FeedbackFact>> chainFeedback = new HashMap<>();
            for (ReviewFact review : stats.reviews()) {
                for (FindingFact finding : figures.findings(review)) {
                    chains.putIfAbsent(finding.chain(), finding);
                    chainFeedback.computeIfAbsent(finding.chain(), key -> new ArrayList<>())
                            .addAll(figures.feedback(finding));
                }
            }
            Set<Long> lastChains = stats.resolvable()
                    ? figures.chainsOf(stats.lastReview()) : Set.of();
            Set<Long> startedLast = new HashSet<>();
            if (stats.resolvable()) {
                for (FindingFact finding : figures.findings(stats.lastReview())) {
                    if (finding.originId() == null || finding.originId() == finding.id()) {
                        startedLast.add(finding.chain());
                    }
                }
            }
            for (Map.Entry<Long, FindingFact> chain : chains.entrySet()) {
                List<FeedbackFact> feedback = chainFeedback.getOrDefault(chain.getKey(), List.of());
                boolean useful = feedback.stream().anyMatch(f -> f.verdict() == FeedbackVerdict.USEFUL);
                boolean resolvedLater = stats.resolvable() && !lastChains.contains(chain.getKey())
                        && !startedLast.contains(chain.getKey());
                if (useful || resolvedLater) {
                    int severity = chain.getValue().severity().ordinal();
                    accepted[severity]++;
                    if (bucket >= 0) {
                        valuePerBucket[bucket] += minutes(settings, chain.getValue().severity());
                    }
                } else if (feedback.stream().anyMatch(f -> f.verdict() == FeedbackVerdict.INCORRECT)) {
                    incorrect++;
                    if (bucket >= 0) {
                        valuePerBucket[bucket] -= settings.getMinutesIncorrect();
                    }
                }
            }
        }
        double rate = settings.getHourlyRate().doubleValue();
        double hours = (accepted[0] * settings.getMinutesBlocker() + accepted[1] * settings.getMinutesMedium()
                + accepted[2] * settings.getMinutesLow() - incorrect * settings.getMinutesIncorrect()) / 60.0;
        double value = hours * rate;
        long reviews = figures.finalizedIn(in.window()).size();

        List<Kpi> kpis = new ArrayList<>();
        kpis.add(new Kpi("reviewQuality.kpi.aiCost", figures.costText(total, 1), "reviewQuality.kpi.aiCost.detail",
                new Object[]{figures.costText(total, reviews)}, null, "secondary", "reviewQuality.kpi.aiCost.hint",
                null));
        kpis.add(new Kpi("reviewQuality.kpi.costPerBlocker",
                accepted[0] == 0 ? "–" : figures.costText(total, accepted[0]),
                "reviewQuality.kpi.costPerBlocker.detail", new Object[]{accepted[0]}, null, "secondary",
                "reviewQuality.kpi.costPerBlocker.hint", null));
        kpis.add(new Kpi("reviewQuality.kpi.hoursSaved", fmt.number(hours, 0), "reviewQuality.kpi.hoursSaved.detail",
                new Object[]{accepted[0] + accepted[1] + accepted[2], incorrect}, null, "secondary",
                "reviewQuality.kpi.hoursSaved.hint", null));
        boolean returnKnown = money && total.money() > 0;
        kpis.add(new Kpi("reviewQuality.kpi.return", returnKnown ? fmt.number(value / total.money(), 1) + "×" : "–",
                "reviewQuality.kpi.return.detail", new Object[]{fmt.money(value, settings.getCurrency())}, null,
                "secondary", "reviewQuality.kpi.return.hint", null));

        List<Double> costs = new ArrayList<>();
        List<Double> values = new ArrayList<>();
        for (int b = 0; b < buckets.size(); b++) {
            costs.add(round(costPerBucket[b], 2));
            values.add(round(valuePerBucket[b] / 60.0 * rate, 2));
        }
        List<Map<String, Object>> series = new ArrayList<>();
        series.add(series(texts.get(money ? "reviewQuality.chart.aiCostMoney" : "reviewQuality.chart.aiCostTokens",
                settings.getCurrency()), costs, LOW_COLOR, "bar", money ? "y" : "y2"));
        series.add(series(texts.get("reviewQuality.chart.estimatedValue", settings.getCurrency()), values, OK_COLOR,
                "line", "y"));
        Map<String, Object> charts = new LinkedHashMap<>();
        Map<String, Object> chart = chart("mixed", figures.labels(buckets), series);
        chart.put("y2Title", money ? null : texts.get("reviewQuality.chart.tokens"));
        charts.put("costChart", chart);
        return new CostView(kpis, charts, settings, money, total.unpricedTokens() > 0 && money
                ? fmt.compact(total.unpricedTokens()) : null, figures.costText(reviewsCost, 1),
                figures.costText(followUps, 1),
                List.of(new Since("reviewQuality.since.runLinks", in.data().since().runLinks()),
                        new Since("reviewQuality.since.fingerprints", in.data().since().fingerprints())));
    }

    private static int minutes(ReviewQualitySettings settings, ReviewSeverity severity) {
        return switch (severity) {
            case BLOCKER -> settings.getMinutesBlocker();
            case MEDIUM -> settings.getMinutesMedium();
            case LOW -> settings.getMinutesLow();
        };
    }
}
