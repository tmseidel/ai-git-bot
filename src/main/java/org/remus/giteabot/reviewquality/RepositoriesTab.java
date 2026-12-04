package org.remus.giteabot.reviewquality;

import org.remus.giteabot.reviewquality.ReviewQualityFigures.Cost;
import org.remus.giteabot.reviewquality.ReviewQualityFigures.Inputs;
import org.remus.giteabot.reviewquality.ReviewQualityFigures.PrStats;
import org.remus.giteabot.reviewquality.model.ReviewQualityFacts.ReviewFact;
import org.remus.giteabot.reviewquality.model.ReviewQualityFacts.RunUsage;
import org.remus.giteabot.reviewquality.model.ReviewQualityViews.RepositoriesView;
import org.remus.giteabot.reviewquality.model.ReviewQualityViews.RepositoryRow;
import org.remus.giteabot.reviewquality.model.ReviewQualityViews.SeverityMix;
import org.remus.giteabot.reviewquality.model.ReviewQualityViews.Since;
import org.remus.giteabot.reviewui.ReviewUiViews.PageOf;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.remus.giteabot.reviewquality.ReviewQualityCharts.sparkline;

/** The "Repositories" tab: one row per repository, the ones with the most blockers per pull request first. */
final class RepositoriesTab {

    private final ReviewQualityFigures figures;
    private final Inputs in;
    private final ReviewQualityFormats fmt;

    RepositoriesTab(ReviewQualityFigures figures) {
        this.figures = figures;
        this.in = figures.inputs();
        this.fmt = figures.fmt();
    }

    RepositoriesView view(int pageIndex, int pageSize, Function<String, String> reviewsQuery) {
        Map<String, List<PrStats>> byProject = new TreeMap<>();
        for (PrStats stats : figures.prs(in.window())) {
            byProject.computeIfAbsent(stats.key().project(), key -> new ArrayList<>()).add(stats);
        }
        Map<String, List<ReviewFact>> reviewsByProject = figures.finalizedIn(in.window()).stream()
                .collect(Collectors.groupingBy(review -> review.owner() + "/" + review.repo()));
        Map<String, Cost> costByProject = new HashMap<>();
        for (RunUsage run : figures.runsIn(in.window())) {
            costByProject.merge(run.owner() + "/" + run.repo(), figures.cost(run), Cost::plus);
        }
        List<Instant> buckets = figures.buckets(in.window());
        List<RepositoryRow> all = new ArrayList<>();
        byProject.forEach((project, prs) -> {
            int[] totals = new int[3];
            for (PrStats stats : prs) {
                totals[0] += stats.first().blocker();
                totals[1] += stats.first().medium();
                totals[2] += stats.first().low();
            }
            int findings = totals[0] + totals[1] + totals[2];
            List<ReviewFact> reviews = reviewsByProject.getOrDefault(project, List.of());
            double blockersPerPr = (double) totals[0] / prs.size();
            all.add(new RepositoryRow(project, prs.size(), reviews.size(), fmt.ratio(reviews.size(), prs.size(), 1),
                    fmt.ratio(findings, prs.size(), 1), fmt.ratio(totals[0], prs.size(), 2), blockersPerPr,
                    mix(totals), figures.resolvedShare(prs), figures.precision(figures.findingsOf(reviews)),
                    sparkline(figures.findingsPerPrByBucket(prs, buckets), buckets.size()),
                    figures.costText(costByProject.getOrDefault(project, Cost.NONE), prs.size()),
                    reviewsQuery.apply(project)));
        });
        all.sort(Comparator.comparingDouble(RepositoryRow::blockersPerPrValue).reversed()
                .thenComparing(RepositoryRow::project));
        return new RepositoriesView(new PageOf<>(PageOf.slice(all, pageIndex, pageSize), pageIndex + 1, pageSize,
                all.size()),
                List.of(new Since("reviewQuality.since.fingerprints", in.data().since().fingerprints()),
                        new Since("reviewQuality.since.runLinks", in.data().since().runLinks())));
    }

    private static SeverityMix mix(int[] totals) {
        int sum = totals[0] + totals[1] + totals[2];
        if (sum == 0) {
            return new SeverityMix(0, 0, 0);
        }
        int blocker = (int) Math.round(100.0 * totals[0] / sum);
        int medium = (int) Math.round(100.0 * totals[1] / sum);
        return new SeverityMix(blocker, medium, Math.max(0, 100 - blocker - medium));
    }
}
