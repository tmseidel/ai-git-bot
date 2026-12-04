package org.remus.giteabot.reviewquality;

import org.remus.giteabot.reviewquality.model.ReviewQualityViews.Sparkline;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;

/** The chart models of the Review quality page, as the page script reads them. */
final class ReviewQualityCharts {

    static final String BLOCKER_COLOR = "#dc3545";
    static final String MEDIUM_COLOR = "#e0a800";
    static final String LOW_COLOR = "#8c959f";
    static final String OK_COLOR = "#198754";
    static final String INFO_COLOR = "#0d6efd";

    private ReviewQualityCharts() {
    }

    static Map<String, Object> chart(String kind, List<String> labels, List<Map<String, Object>> series) {
        Map<String, Object> chart = new LinkedHashMap<>();
        chart.put("kind", kind);
        chart.put("labels", labels);
        chart.put("series", series);
        return chart;
    }

    static Map<String, Object> series(String label, List<Double> data, String color, String type, String axis) {
        Map<String, Object> series = new LinkedHashMap<>();
        series.put("label", label);
        series.put("data", data);
        series.put("color", color);
        series.put("type", type);
        series.put("axis", axis);
        return series;
    }

    /**
     * A sparkline through {@code {bucket index, value}} points of a period with {@code bucketCount}
     * buckets, scaled to the value range; {@code null} with fewer than two points.
     */
    static Sparkline sparkline(List<double[]> points, int bucketCount) {
        if (points.size() < 2) {
            return null;
        }
        double min = points.stream().mapToDouble(p -> p[1]).min().orElse(0);
        double max = points.stream().mapToDouble(p -> p[1]).max().orElse(0);
        double span = max - min == 0 ? 1 : max - min;
        int last = Math.max(1, bucketCount - 1);
        String svg = points.stream().map(p -> String.format(Locale.ROOT, "%.1f,%.1f",
                        p[0] / last * Sparkline.WIDTH, Sparkline.HEIGHT - 2 - (p[1] - min) / span * (Sparkline.HEIGHT - 4)))
                .collect(Collectors.joining(" "));
        return new Sparkline(svg, points.getLast()[1] < points.getFirst()[1]);
    }

    static Double round(double value, int decimals) {
        double factor = Math.pow(10, decimals);
        return Math.round(value * factor) / factor;
    }
}
