package org.remus.giteabot.reviewquality;

import org.remus.giteabot.review.structured.model.ReviewSeverity;
import org.remus.giteabot.reviewquality.ReviewQualityFigures.Inputs;
import org.remus.giteabot.reviewquality.ReviewQualityFigures.PrStats;
import org.remus.giteabot.reviewquality.ReviewQualityFigures.Texts;
import org.remus.giteabot.reviewquality.model.ReviewQualityFacts.FindingFact;
import org.remus.giteabot.reviewquality.model.ReviewQualityFacts.PrKey;
import org.remus.giteabot.reviewquality.model.ReviewQualityViews.HotSpotRow;
import org.remus.giteabot.reviewquality.model.ReviewQualityViews.TopicsView;
import org.remus.giteabot.reviewui.ReviewUiViews.PageOf;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.remus.giteabot.reviewquality.ReviewQualityCharts.BLOCKER_COLOR;
import static org.remus.giteabot.reviewquality.ReviewQualityCharts.INFO_COLOR;
import static org.remus.giteabot.reviewquality.ReviewQualityCharts.OK_COLOR;
import static org.remus.giteabot.reviewquality.ReviewQualityCharts.chart;
import static org.remus.giteabot.reviewquality.ReviewQualityCharts.round;
import static org.remus.giteabot.reviewquality.ReviewQualityCharts.series;

/** The "Categories and hot spots" tab: the share of each finding category and the directories with most findings. */
final class TopicsTab {

    private final ReviewQualityFigures figures;
    private final Inputs in;
    private final Texts texts;

    TopicsTab(ReviewQualityFigures figures) {
        this.figures = figures;
        this.in = figures.inputs();
        this.texts = figures.texts();
    }

    TopicsView view(int depth, int pageIndex, int pageSize) {
        List<PrStats> prs = figures.prs(in.window());
        Map<String, Long> now = categoryCounts(prs);
        Map<String, Long> before = in.comparison() == null ? null : categoryCounts(figures.prs(in.comparison()));
        long total = now.values().stream().mapToLong(Long::longValue).sum();
        long totalBefore = before == null ? 0 : before.values().stream().mapToLong(Long::longValue).sum();
        List<Map.Entry<String, Long>> sorted = now.entrySet().stream()
                .sorted(Map.Entry.<String, Long>comparingByValue().reversed().thenComparing(Map.Entry.comparingByKey()))
                .limit(15).toList();
        List<String> labels = new ArrayList<>();
        List<Double> shares = new ArrayList<>();
        List<Double> changes = new ArrayList<>();
        for (Map.Entry<String, Long> entry : sorted) {
            labels.add(entry.getKey());
            double share = total == 0 ? 0 : 100.0 * entry.getValue() / total;
            shares.add(round(share, 1));
            if (before != null && totalBefore > 0) {
                changes.add(round(share - 100.0 * before.getOrDefault(entry.getKey(), 0L) / totalBefore, 1));
            }
        }
        List<Map<String, Object>> series = new ArrayList<>();
        series.add(series(texts.get("reviewQuality.chart.share"), shares, INFO_COLOR, "bar", "x"));
        if (!changes.isEmpty()) {
            Map<String, Object> change = series(texts.get("reviewQuality.chart.change"), changes, OK_COLOR, "bar", "x");
            change.put("colors", changes.stream().map(value -> value != null && value > 0 ? BLOCKER_COLOR : OK_COLOR).toList());
            series.add(change);
        }
        Map<String, Object> charts = new LinkedHashMap<>();
        charts.put("categoryChart", chart("hbar", labels, series));

        Map<String, long[]> spots = new HashMap<>();
        Map<String, Set<PrKey>> spotPrs = new HashMap<>();
        Map<String, Map<String, Integer>> spotCategories = new HashMap<>();
        for (PrStats stats : prs) {
            for (FindingFact finding : figures.findings(stats.firstReview())) {
                if (finding.severity() == ReviewSeverity.LOW) {
                    continue;
                }
                String key = stats.key().project() + "\u0000" + directory(finding.path(), depth);
                spots.computeIfAbsent(key, k -> new long[1])[0]++;
                spotPrs.computeIfAbsent(key, k -> new HashSet<>()).add(stats.key());
                spotCategories.computeIfAbsent(key, k -> new HashMap<>()).merge(finding.category(), 1, Integer::sum);
            }
        }
        List<HotSpotRow> rows = spots.entrySet().stream().map(entry -> {
            String[] parts = entry.getKey().split("\u0000", 2);
            String top = spotCategories.get(entry.getKey()).entrySet().stream()
                    .sorted(Map.Entry.<String, Integer>comparingByValue().reversed().thenComparing(Map.Entry.comparingByKey()))
                    .map(Map.Entry::getKey).findFirst().orElse(null);
            return new HotSpotRow(parts[0], parts[1], entry.getValue()[0], spotPrs.get(entry.getKey()).size(), top);
        }).sorted(Comparator.comparingLong(HotSpotRow::findings).reversed()
                .thenComparing(HotSpotRow::project).thenComparing(HotSpotRow::directory)).toList();
        return new TopicsView(charts, new PageOf<>(PageOf.slice(rows, pageIndex, pageSize), pageIndex + 1,
                pageSize, rows.size()), depth);
    }

    private Map<String, Long> categoryCounts(List<PrStats> prs) {
        Map<String, Long> counts = new HashMap<>();
        for (PrStats stats : prs) {
            for (FindingFact finding : figures.findings(stats.firstReview())) {
                counts.merge(finding.category(), 1L, Long::sum);
            }
        }
        return counts;
    }

    /** The first {@code depth} directories of {@code path}; the repository root is "/". */
    static String directory(String path, int depth) {
        if (path == null || path.isBlank()) {
            return "";
        }
        String normalized = path.trim().replace('\\', '/');
        while (normalized.startsWith("./") || normalized.startsWith("/")) {
            normalized = normalized.startsWith("./") ? normalized.substring(2) : normalized.substring(1);
        }
        int slash = normalized.lastIndexOf('/');
        if (slash < 0) {
            return "/";
        }
        String[] segments = normalized.substring(0, slash).split("/");
        int keep = Math.min(depth, segments.length);
        return String.join("/", Arrays.copyOf(segments, keep)) + "/";
    }
}
