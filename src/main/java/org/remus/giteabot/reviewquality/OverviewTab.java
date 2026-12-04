package org.remus.giteabot.reviewquality;

import org.remus.giteabot.review.structured.model.ReviewConclusion;
import org.remus.giteabot.review.structured.model.ReviewSeverity;
import org.remus.giteabot.review.structured.model.ReviewState;
import org.remus.giteabot.reviewquality.ReviewQualityFigures.Cost;
import org.remus.giteabot.reviewquality.ReviewQualityFigures.Inputs;
import org.remus.giteabot.reviewquality.ReviewQualityFigures.PrStats;
import org.remus.giteabot.reviewquality.ReviewQualityFigures.Texts;
import org.remus.giteabot.reviewquality.model.ReviewQualityFacts.FindingFact;
import org.remus.giteabot.reviewquality.model.ReviewQualityFacts.ReviewFact;
import org.remus.giteabot.reviewquality.model.ReviewQualityViews.Kpi;
import org.remus.giteabot.reviewquality.model.ReviewQualityViews.OverviewView;
import org.remus.giteabot.reviewquality.model.ReviewQualityViews.Rate;
import org.remus.giteabot.reviewquality.model.ReviewQualityViews.Since;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.ToIntFunction;

import static org.remus.giteabot.reviewquality.ReviewQualityCharts.BLOCKER_COLOR;
import static org.remus.giteabot.reviewquality.ReviewQualityCharts.INFO_COLOR;
import static org.remus.giteabot.reviewquality.ReviewQualityCharts.LOW_COLOR;
import static org.remus.giteabot.reviewquality.ReviewQualityCharts.MEDIUM_COLOR;
import static org.remus.giteabot.reviewquality.ReviewQualityCharts.OK_COLOR;
import static org.remus.giteabot.reviewquality.ReviewQualityCharts.chart;
import static org.remus.giteabot.reviewquality.ReviewQualityCharts.round;
import static org.remus.giteabot.reviewquality.ReviewQualityCharts.series;

/** The "Overview" tab: headline figures against the comparison period, the finding trend and conclusions. */
final class OverviewTab {

    private final ReviewQualityFigures figures;
    private final Inputs in;
    private final Texts texts;
    private final ReviewQualityFormats fmt;

    OverviewTab(ReviewQualityFigures figures) {
        this.figures = figures;
        this.in = figures.inputs();
        this.texts = figures.texts();
        this.fmt = figures.fmt();
    }

    OverviewView view() {
        List<Kpi> kpis = new ArrayList<>();
        List<PrStats> prs = figures.prs(in.window());
        List<PrStats> before = in.comparison() == null ? null : figures.prs(in.comparison());
        long reviews = figures.finalizedIn(in.window()).size();

        kpis.add(new Kpi("reviewQuality.kpi.prs", String.valueOf(prs.size()), "reviewQuality.kpi.prs.detail",
                new Object[]{reviews, fmt.ratio(reviews, prs.size(), 1)},
                before == null ? null : percentDelta(prs.size(), before.size()), "secondary",
                "reviewQuality.kpi.prs.hint", null));
        kpis.add(averageKpi("reviewQuality.kpi.findings", "reviewQuality.kpi.findings.hint",
                prs, before, stats -> stats.first().total(), 1));
        kpis.add(averageKpi("reviewQuality.kpi.blockers", "reviewQuality.kpi.blockers.hint",
                prs, before, stats -> stats.first().blocker(), 2));
        Rate resolved = figures.resolvedShare(prs);
        kpis.add(figures.rateKpi("reviewQuality.kpi.resolved", "reviewQuality.kpi.resolved.hint", resolved,
                before == null ? null : figures.resolvedShare(before), false,
                "reviewQuality.kpi.resolved.detail", new Object[]{resolved.denominator()}));
        List<FindingFact> findings = figures.findingsOf(figures.finalizedIn(in.window()));
        Rate precision = figures.precision(findings);
        Rate coverage = figures.coverage(findings);
        kpis.add(figures.rateKpi("reviewQuality.kpi.precision", "reviewQuality.kpi.precision.hint", precision,
                in.comparison() == null ? null
                        : figures.precision(figures.findingsOf(figures.finalizedIn(in.comparison()))), false,
                "reviewQuality.kpi.precision.detail", new Object[]{coverage.text(), coverage.counts()}));
        Cost cost = figures.total(figures.runsIn(in.window()));
        kpis.add(new Kpi("reviewQuality.kpi.costPerPr", figures.costText(cost, prs.size()),
                "reviewQuality.kpi.costPerPr.detail", new Object[]{figures.costText(cost, 1)}, null, "secondary",
                "reviewQuality.kpi.costPerPr.hint", null));

        Map<String, Object> charts = new LinkedHashMap<>();
        charts.put("trendChart", trendChart(prs));
        charts.put("conclusionChart", conclusionChart());
        List<Since> notes = List.of(new Since("reviewQuality.since.fingerprints", in.data().since().fingerprints()),
                new Since("reviewQuality.since.diffSize", in.data().since().diffSize()),
                new Since("reviewQuality.since.runLinks", in.data().since().runLinks()));
        return new OverviewView(kpis, charts, notes);
    }

    private Map<String, Object> trendChart(List<PrStats> prs) {
        List<Instant> buckets = figures.buckets(in.window());
        int n = buckets.size();
        double[][] perPr = new double[3][n];
        double[][] perLines = new double[3][n];
        long[] count = new long[n];
        long[] lines = new long[n];
        for (PrStats stats : prs) {
            int bucket = figures.bucketIndex(buckets, stats.firstReview().createdAt());
            if (bucket < 0) {
                continue;
            }
            count[bucket]++;
            int[] values = {stats.first().blocker(), stats.first().medium(), stats.first().low()};
            Integer changed = stats.firstReview().changedLines();
            for (int s = 0; s < 3; s++) {
                perPr[s][bucket] += values[s];
                if (changed != null && changed > 0) {
                    perLines[s][bucket] += values[s];
                }
            }
            if (changed != null && changed > 0) {
                lines[bucket] += changed;
            }
        }
        List<Map<String, Object>> series = new ArrayList<>();
        List<Map<String, Object>> linesSeries = new ArrayList<>();
        String[] keys = {"reviews.severity.BLOCKER", "reviews.severity.MEDIUM", "reviews.severity.LOW"};
        String[] colors = {BLOCKER_COLOR, MEDIUM_COLOR, LOW_COLOR};
        ReviewSeverity[] severities = {ReviewSeverity.BLOCKER, ReviewSeverity.MEDIUM, ReviewSeverity.LOW};
        for (int s = 0; s < 3; s++) {
            if (!in.severities().contains(severities[s])) {
                continue;
            }
            List<Double> values = new ArrayList<>();
            List<Double> valuesPerLines = new ArrayList<>();
            for (int b = 0; b < n; b++) {
                values.add(count[b] == 0 ? null : round(perPr[s][b] / count[b], 2));
                valuesPerLines.add(lines[b] == 0 ? null : round(perLines[s][b] * 1000.0 / lines[b], 2));
            }
            series.add(series(texts.get(keys[s]), values, colors[s], "bar", "y"));
            linesSeries.add(series(texts.get(keys[s]), valuesPerLines, colors[s], "bar", "y"));
        }
        List<Double> prCounts = new ArrayList<>();
        for (long c : count) {
            prCounts.add((double) c);
        }
        series.add(series(texts.get("reviewQuality.chart.prsReviewed"), prCounts, INFO_COLOR, "line", "y2"));
        linesSeries.add(series(texts.get("reviewQuality.chart.prsReviewed"), prCounts, INFO_COLOR, "line", "y2"));
        Map<String, Object> chart = chart("stacked", figures.labels(buckets), series);
        chart.put("alternative", linesSeries);
        chart.put("yTitle", texts.get("reviewQuality.chart.findingsPerPr"));
        chart.put("yTitleAlternative", texts.get("reviewQuality.chart.findingsPerKloc"));
        chart.put("y2Title", texts.get("reviewQuality.chart.prs"));
        return chart;
    }

    private Map<String, Object> conclusionChart() {
        Map<String, Long> counts = new LinkedHashMap<>();
        for (ReviewConclusion conclusion : ReviewConclusion.values()) {
            counts.put(conclusion.name(), 0L);
        }
        long failed = 0;
        for (ReviewFact review : in.data().reviews()) {
            if (!in.window().contains(review.createdAt())) {
                continue;
            }
            if (review.finalized() && review.conclusion() != null) {
                counts.merge(review.conclusion().name(), 1L, Long::sum);
            } else if (review.state() != ReviewState.DRAFT && review.state() != ReviewState.FINALIZED) {
                failed++;
            }
        }
        List<String> labels = new ArrayList<>();
        List<Double> values = new ArrayList<>();
        counts.forEach((conclusion, value) -> {
            labels.add(texts.get("reviews.conclusion." + conclusion));
            values.add((double) value);
        });
        labels.add(texts.get("reviewQuality.chart.failedCancelled"));
        values.add((double) failed);
        Map<String, Object> dataset = series(null, values, null, "doughnut", null);
        dataset.put("colors", List.of(MEDIUM_COLOR, OK_COLOR, LOW_COLOR, BLOCKER_COLOR));
        return chart("doughnut", labels, List.of(dataset));
    }

    private Kpi averageKpi(String label, String hint, List<PrStats> prs, List<PrStats> before,
                           ToIntFunction<PrStats> value, int decimals) {
        double now = prs.isEmpty() ? 0 : prs.stream().mapToInt(value).average().orElse(0);
        String delta = null;
        String tone = "secondary";
        if (before != null && !before.isEmpty() && !prs.isEmpty()) {
            double previous = before.stream().mapToInt(value).average().orElse(0);
            double change = now - previous;
            delta = texts.get(change < 0 ? "reviewQuality.delta.down" : "reviewQuality.delta.up",
                    fmt.number(Math.abs(change), decimals));
            tone = change < 0 ? "success" : change > 0 ? "danger" : "secondary";
        }
        return new Kpi(label, prs.isEmpty() ? "–" : fmt.number(now, decimals), "reviewQuality.kpi.firstReview",
                new Object[0], delta, tone, hint, null);
    }

    private String percentDelta(long now, long before) {
        if (before == 0) {
            return null;
        }
        long change = Math.round(100.0 * (now - before) / before);
        return texts.get("reviewQuality.delta.percent", (change > 0 ? "+" : "") + change);
    }
}
