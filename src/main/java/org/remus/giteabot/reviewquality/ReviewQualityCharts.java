package org.remus.giteabot.reviewquality;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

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

    static Double round(double value, int decimals) {
        double factor = Math.pow(10, decimals);
        return Math.round(value * factor) / factor;
    }
}
