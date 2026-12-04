package org.remus.giteabot.reviewquality;

import org.remus.giteabot.reviewquality.ReviewQualityFigures.Inputs;
import org.remus.giteabot.reviewquality.ReviewQualityFigures.PrStats;
import org.remus.giteabot.reviewquality.model.ReviewQualityFacts.FindingFact;
import org.remus.giteabot.reviewquality.model.ReviewQualityViews.AuthorRow;
import org.remus.giteabot.reviewquality.model.ReviewQualityViews.AuthorsView;
import org.remus.giteabot.reviewquality.model.ReviewQualityViews.Since;
import org.remus.giteabot.reviewui.ReviewUiViews.PageOf;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static org.remus.giteabot.reviewquality.ReviewQualityCharts.sparkline;

/**
 * The "Authors" tab: one row per pull request author, authors with fewer than the minimum number of
 * pull requests grouped as "others". Only computed when author metrics are enabled.
 */
final class AuthorsTab {

    private final ReviewQualityFigures figures;
    private final Inputs in;
    private final ReviewQualityFormats fmt;

    AuthorsTab(ReviewQualityFigures figures) {
        this.figures = figures;
        this.in = figures.inputs();
        this.fmt = figures.fmt();
    }

    AuthorsView view(boolean enabled, int minPrs, int pageIndex, int pageSize) {
        List<Since> notes = List.of(new Since("reviewQuality.since.authors", in.data().since().authors()));
        if (!enabled) {
            return new AuthorsView(false, minPrs, new PageOf<>(List.of(), 1, pageSize, 0), notes);
        }
        Map<String, List<PrStats>> byAuthor = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        for (PrStats stats : figures.prs(in.window())) {
            String author = stats.firstReview().author();
            if (author != null && !author.isBlank()) {
                byAuthor.computeIfAbsent(author.trim(), key -> new ArrayList<>()).add(stats);
            }
        }
        List<Instant> buckets = figures.buckets(in.window());
        List<AuthorRow> rows = new ArrayList<>();
        List<PrStats> others = new ArrayList<>();
        int otherAuthors = 0;
        for (Map.Entry<String, List<PrStats>> entry : byAuthor.entrySet()) {
            if (entry.getValue().size() < minPrs) {
                others.addAll(entry.getValue());
                otherAuthors++;
            } else {
                rows.add(authorRow(entry.getKey(), false, 0, entry.getValue(), buckets));
            }
        }
        if (!others.isEmpty()) {
            rows.add(authorRow(null, true, otherAuthors, others, buckets));
        }
        return new AuthorsView(true, minPrs, new PageOf<>(PageOf.slice(rows, pageIndex, pageSize),
                pageIndex + 1, pageSize, rows.size()), notes);
    }

    private AuthorRow authorRow(String author, boolean others, int othersCount, List<PrStats> prs,
                                List<Instant> buckets) {
        int findings = 0;
        int blockers = 0;
        int rounds = 0;
        Map<String, Integer> categories = new HashMap<>();
        for (PrStats stats : prs) {
            findings += stats.first().total();
            blockers += stats.first().blocker();
            rounds += stats.rounds();
            for (FindingFact finding : figures.findings(stats.firstReview())) {
                categories.merge(finding.category(), 1, Integer::sum);
            }
        }
        List<String> top = categories.entrySet().stream()
                .sorted(Map.Entry.<String, Integer>comparingByValue().reversed().thenComparing(Map.Entry.comparingByKey()))
                .limit(3).map(Map.Entry::getKey).toList();
        return new AuthorRow(author, others, othersCount, prs.size(), fmt.ratio(findings, prs.size(), 1),
                fmt.ratio(blockers, prs.size(), 2), top, figures.resolvedShare(prs), fmt.ratio(rounds, prs.size(), 1),
                sparkline(figures.findingsPerPrByBucket(prs, buckets), buckets.size()));
    }
}
