package org.remus.giteabot.reviewquality;

import org.remus.giteabot.reviewquality.ReviewQualityFigures.Inputs;
import org.remus.giteabot.reviewquality.ReviewQualityFigures.PrStats;
import org.remus.giteabot.reviewquality.ReviewQualityFigures.Texts;
import org.remus.giteabot.reviewquality.entity.PrOutcome;
import org.remus.giteabot.reviewquality.model.ReviewQualityFacts.OutcomeFact;
import org.remus.giteabot.reviewquality.model.ReviewQualityFacts.PrKey;
import org.remus.giteabot.reviewquality.model.ReviewQualityFacts.ReviewFact;
import org.remus.giteabot.reviewquality.model.ReviewQualityViews.Counts;
import org.remus.giteabot.reviewquality.model.ReviewQualityViews.Kpi;
import org.remus.giteabot.reviewquality.model.ReviewQualityViews.PrRow;
import org.remus.giteabot.reviewquality.model.ReviewQualityViews.PrsView;
import org.remus.giteabot.reviewquality.model.ReviewQualityViews.Rate;
import org.remus.giteabot.reviewquality.model.ReviewQualityViews.Since;
import org.remus.giteabot.reviewui.ReviewUiViews.PageOf;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

import static org.remus.giteabot.reviewquality.ReviewQualityCharts.BLOCKER_COLOR;
import static org.remus.giteabot.reviewquality.ReviewQualityCharts.INFO_COLOR;
import static org.remus.giteabot.reviewquality.ReviewQualityCharts.chart;
import static org.remus.giteabot.reviewquality.ReviewQualityCharts.round;
import static org.remus.giteabot.reviewquality.ReviewQualityCharts.series;

/** The "Pull requests" tab: rounds to clean, blockers at merge and the pull requests reviewed more than once. */
final class PullRequestsTab {

    private final ReviewQualityFigures figures;
    private final Inputs in;
    private final Texts texts;
    private final ReviewQualityFormats fmt;

    PullRequestsTab(ReviewQualityFigures figures) {
        this.figures = figures;
        this.in = figures.inputs();
        this.texts = figures.texts();
        this.fmt = figures.fmt();
    }

    PrsView view(int pageIndex, int pageSize, Function<PrKey, String> reviewsQuery) {
        List<PrStats> prs = figures.prs(in.window());
        List<Kpi> kpis = new ArrayList<>();
        List<Integer> toClean = prs.stream().map(PrStats::roundsToClean).filter(Objects::nonNull).sorted().toList();
        long withBlockers = prs.stream().filter(stats -> stats.first().blocker() > 0).count();
        kpis.add(new Kpi("reviewQuality.kpi.roundsToClean", toClean.isEmpty() ? "–" : fmt.number(median(toClean), 1),
                "reviewQuality.kpi.roundsToClean.detail", new Object[]{toClean.size(), withBlockers}, null,
                "secondary", "reviewQuality.kpi.roundsToClean.hint", null));
        List<PrStats> merged = prs.stream().filter(stats -> stats.outcome() != null
                && stats.outcome().state() == PrOutcome.State.MERGED).toList();
        Rate atMerge = figures.rate(merged.stream().filter(PrStats::blockersAtMerge).count(), merged.size());
        kpis.add(new Kpi("reviewQuality.kpi.blockersAtMerge", atMerge.text(), "reviewQuality.kpi.blockersAtMerge.detail",
                new Object[]{atMerge.numerator(), atMerge.denominator()}, null, "secondary",
                "reviewQuality.kpi.blockersAtMerge.hint", atMerge.counts()));
        Rate resolved = figures.resolvedShare(prs);
        kpis.add(new Kpi("reviewQuality.kpi.resolved", resolved.text(), "reviewQuality.kpi.resolved.detail",
                new Object[]{resolved.denominator()}, null, "secondary", "reviewQuality.kpi.resolved.hint",
                resolved.counts()));

        List<PrStats> repeated = prs.stream().filter(stats -> stats.rounds() >= 2)
                .sorted(Comparator.comparing((PrStats stats) -> stats.lastReview().createdAt()).reversed())
                .toList();
        List<PrRow> rows = PageOf.slice(repeated, pageIndex, pageSize).stream().map(stats -> {
            ReviewFact first = stats.firstReview();
            OutcomeFact outcome = stats.outcome();
            String outcomeKey = outcome == null ? "reviewQuality.outcome.open"
                    : "reviewQuality.outcome." + outcome.state().name().toLowerCase(Locale.ROOT);
            Long days = outcome != null && outcome.state() == PrOutcome.State.MERGED && outcome.closedAt() != null
                    ? Math.max(0, Duration.between(first.createdAt(), outcome.closedAt()).toDays()) : null;
            String title = stats.reviews().stream().map(ReviewFact::title).filter(Objects::nonNull)
                    .reduce((a, b) -> b).orElse(null);
            String author = stats.reviews().stream().map(ReviewFact::author).filter(Objects::nonNull)
                    .reduce((a, b) -> b).orElse(null);
            return new PrRow(stats.key().project(), stats.key().number(), title, author,
                    in.data().botNames().get(stats.key().botId()), stats.rounds(), stats.first(), stats.last(),
                    stats.resolved(), stats.persisting(), stats.added(), stats.last().blocker(), outcomeKey, days,
                    stats.blockersAtMerge(), reviewsQuery.apply(stats.key()));
        }).toList();

        Map<String, Object> charts = new LinkedHashMap<>();
        charts.put("roundsChart", roundsChart(prs));
        List<Since> notes = List.of(new Since("reviewQuality.since.fingerprints", in.data().since().fingerprints()),
                new Since("reviewQuality.since.outcomes", in.data().since().outcomes()));
        return new PrsView(kpis, new PageOf<>(rows, pageIndex + 1, pageSize, repeated.size()), charts, notes);
    }

    private Map<String, Object> roundsChart(List<PrStats> prs) {
        double[] all = new double[4];
        double[] blockers = new double[4];
        long[] count = new long[4];
        for (PrStats stats : prs) {
            for (int round = 0; round < stats.rounds(); round++) {
                int slot = Math.min(round, 3);
                Counts counts = figures.counts(stats.reviews().get(round));
                all[slot] += counts.total();
                blockers[slot] += counts.blocker();
                count[slot]++;
            }
        }
        List<Double> allValues = new ArrayList<>();
        List<Double> blockerValues = new ArrayList<>();
        for (int slot = 0; slot < 4; slot++) {
            allValues.add(count[slot] == 0 ? null : round(all[slot] / count[slot], 2));
            blockerValues.add(count[slot] == 0 ? null : round(blockers[slot] / count[slot], 2));
        }
        List<String> labels = List.of(texts.get("reviewQuality.chart.round", 1), texts.get("reviewQuality.chart.round", 2),
                texts.get("reviewQuality.chart.round", 3), texts.get("reviewQuality.chart.roundPlus", 4));
        return chart("line", labels, List.of(
                series(texts.get("reviewQuality.chart.openFindings"), allValues, INFO_COLOR, "line", "y"),
                series(texts.get("reviews.severity.BLOCKER"), blockerValues, BLOCKER_COLOR, "line", "y")));
    }

    private static double median(List<Integer> sorted) {
        int n = sorted.size();
        return n % 2 == 1 ? sorted.get(n / 2) : (sorted.get(n / 2 - 1) + sorted.get(n / 2)) / 2.0;
    }
}
