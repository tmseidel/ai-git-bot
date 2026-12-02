package org.remus.giteabot.reviewquality;

import org.remus.giteabot.learning.feedback.model.FeedbackVerdict;
import org.remus.giteabot.learning.knowledge.LessonPathScope;
import org.remus.giteabot.reviewquality.ReviewQualityFigures.Inputs;
import org.remus.giteabot.reviewquality.ReviewQualityFigures.Texts;
import org.remus.giteabot.reviewquality.ReviewQualityLoader.ActiveLesson;
import org.remus.giteabot.reviewquality.model.ReviewQualityFacts.FeedbackFact;
import org.remus.giteabot.reviewquality.model.ReviewQualityFacts.FindingFact;
import org.remus.giteabot.reviewquality.model.ReviewQualityFacts.ReviewFact;
import org.remus.giteabot.reviewquality.model.ReviewQualityFilterForm.Window;
import org.remus.giteabot.reviewquality.model.ReviewQualityViews.AccuracyView;
import org.remus.giteabot.reviewquality.model.ReviewQualityViews.Kpi;
import org.remus.giteabot.reviewquality.model.ReviewQualityViews.LessonRow;
import org.remus.giteabot.reviewquality.model.ReviewQualityViews.Rate;
import org.remus.giteabot.reviewquality.model.ReviewQualityViews.WrongRow;
import org.remus.giteabot.reviewui.ReviewUiViews.PageOf;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.function.Predicate;

import static org.remus.giteabot.reviewquality.ReviewQualityCharts.BLOCKER_COLOR;
import static org.remus.giteabot.reviewquality.ReviewQualityCharts.INFO_COLOR;
import static org.remus.giteabot.reviewquality.ReviewQualityCharts.LOW_COLOR;
import static org.remus.giteabot.reviewquality.ReviewQualityCharts.MEDIUM_COLOR;
import static org.remus.giteabot.reviewquality.ReviewQualityCharts.OK_COLOR;
import static org.remus.giteabot.reviewquality.ReviewQualityCharts.chart;
import static org.remus.giteabot.reviewquality.ReviewQualityCharts.series;
import static org.remus.giteabot.reviewquality.ReviewQualityFigures.judged;

/**
 * The "Accuracy and lessons" tab: precision and coverage of feedback, the categories judged wrong most
 * often, and each active lesson's incorrect feedback before and after its activation.
 */
final class AccuracyTab {

    /** Days before and after a lesson's activation that are compared. */
    static final int LESSON_WINDOW_DAYS = 30;
    static final int WRONG_ROWS = 10;

    private final ReviewQualityFigures figures;
    private final Inputs in;
    private final Texts texts;
    private final ReviewQualityFormats fmt;

    AccuracyTab(ReviewQualityFigures figures) {
        this.figures = figures;
        this.in = figures.inputs();
        this.texts = figures.texts();
        this.fmt = figures.fmt();
    }

    AccuracyView view(List<ActiveLesson> lessons, int pageIndex, int pageSize, Function<String, String> proposeQuery) {
        List<FindingFact> findings = figures.findingsOf(figures.finalizedIn(in.window()));
        Rate precision = figures.precision(findings);
        Rate coverage = figures.coverage(findings);
        List<Kpi> kpis = List.of(
                figures.rateKpi("reviewQuality.kpi.precision", "reviewQuality.kpi.precision.hint", precision,
                        in.comparison() == null ? null
                                : figures.precision(figures.findingsOf(figures.finalizedIn(in.comparison()))), false,
                        "reviewQuality.kpi.judged", new Object[]{precision.denominator()}),
                figures.rateKpi("reviewQuality.kpi.coverage", "reviewQuality.kpi.coverage.hint", coverage, null, false,
                        "reviewQuality.kpi.coverage.detail", new Object[]{coverage.numerator(), coverage.denominator()}),
                new Kpi("reviewQuality.kpi.activeLessons", String.valueOf(lessons.size()),
                        "reviewQuality.kpi.activeLessons.detail",
                        new Object[]{lessons.stream().filter(ActiveLesson::reviewRequired).count()}, null, "secondary",
                        "reviewQuality.kpi.activeLessons.hint", null));

        Map<String, Object> charts = new LinkedHashMap<>();
        charts.put("verdictChart", verdictChart());

        Map<String, long[]> byCategory = new HashMap<>();
        for (FindingFact finding : findings) {
            for (FeedbackFact feedback : figures.feedback(finding)) {
                long[] counts = byCategory.computeIfAbsent(finding.category(), key -> new long[2]);
                if (judged(feedback.verdict())) {
                    counts[0]++;
                    if (feedback.verdict() != FeedbackVerdict.USEFUL) {
                        counts[1]++;
                    }
                }
            }
        }
        Map<String, List<String>> lessonsByCategory = new HashMap<>();
        for (ActiveLesson lesson : lessons) {
            if (lesson.category() != null) {
                lessonsByCategory.computeIfAbsent(lesson.category(), key -> new ArrayList<>()).add(lesson.reference());
            }
        }
        List<WrongRow> wrong = byCategory.entrySet().stream().filter(entry -> entry.getValue()[0] > 0)
                .map(entry -> new WrongRow(entry.getKey(), entry.getValue()[0],
                        figures.rate(entry.getValue()[1], entry.getValue()[0]),
                        lessonsByCategory.getOrDefault(entry.getKey(), List.of()), proposeQuery.apply(entry.getKey())))
                .sorted(Comparator.comparing((WrongRow row) -> row.wrong().sufficient()).reversed()
                        .thenComparing(Comparator.comparingDouble((WrongRow row) ->
                                (double) row.wrong().numerator() / row.wrong().denominator()).reversed())
                        .thenComparing(WrongRow::category))
                .limit(WRONG_ROWS).toList();

        List<LessonRow> rows = PageOf.slice(lessons, pageIndex, pageSize).stream().map(this::lessonRow).toList();
        return new AccuracyView(kpis, charts, wrong, new PageOf<>(rows, pageIndex + 1, pageSize, lessons.size()),
                LESSON_WINDOW_DAYS);
    }

    private Map<String, Object> verdictChart() {
        List<Instant> buckets = figures.buckets(in.window());
        int n = buckets.size();
        FeedbackVerdict[] order = {FeedbackVerdict.USEFUL, FeedbackVerdict.NEEDS_IMPROVEMENT,
                FeedbackVerdict.IRRELEVANT, FeedbackVerdict.INCORRECT};
        String[] colors = {OK_COLOR, MEDIUM_COLOR, LOW_COLOR, BLOCKER_COLOR};
        Map<FeedbackVerdict, double[]> counts = new EnumMap<>(FeedbackVerdict.class);
        for (FeedbackVerdict verdict : order) {
            counts.put(verdict, new double[n]);
        }
        long[] useful = new long[n];
        long[] judged = new long[n];
        for (FeedbackFact feedback : in.data().feedback()) {
            int bucket = in.window().contains(feedback.createdAt())
                    ? figures.bucketIndex(buckets, feedback.createdAt()) : -1;
            if (bucket < 0 || !counts.containsKey(feedback.verdict())) {
                continue;
            }
            counts.get(feedback.verdict())[bucket]++;
            if (feedback.findingId() != null && judged(feedback.verdict())) {
                judged[bucket]++;
                if (feedback.verdict() == FeedbackVerdict.USEFUL) {
                    useful[bucket]++;
                }
            }
        }
        List<Map<String, Object>> series = new ArrayList<>();
        for (int v = 0; v < order.length; v++) {
            List<Double> values = new ArrayList<>();
            for (double value : counts.get(order[v])) {
                values.add(value);
            }
            series.add(series(texts.get("reviews.verdict." + order[v].name()), values, colors[v], "bar", "y"));
        }
        List<Double> precision = new ArrayList<>();
        for (int b = 0; b < n; b++) {
            Integer percent = figures.rate(useful[b], judged[b]).percent();
            precision.add(percent == null ? null : percent.doubleValue());
        }
        series.add(series(texts.get("reviewQuality.chart.precision"), precision, INFO_COLOR, "line", "y2"));
        Map<String, Object> chart = chart("stacked", figures.labels(buckets), series);
        chart.put("yTitle", texts.get("reviewQuality.chart.feedbackRecords"));
        chart.put("y2Title", texts.get("reviewQuality.chart.precisionPercent"));
        chart.put("y2Max", 100);
        return chart;
    }

    private LessonRow lessonRow(ActiveLesson lesson) {
        Instant activated = lesson.activatedAt();
        Window before = new Window(activated.minus(LESSON_WINDOW_DAYS, ChronoUnit.DAYS), activated);
        Instant afterEnd = activated.plus(LESSON_WINDOW_DAYS, ChronoUnit.DAYS);
        Window after = new Window(activated, afterEnd.isAfter(in.now()) ? in.now() : afterEnd);
        Predicate<String> covered = LessonPathScope.covers(lesson.paths());
        long[] beforeStats = lessonStats(lesson, covered, before);
        long[] afterStats = lessonStats(lesson, covered, after);
        return new LessonRow(lesson.reference(), lesson.revision(), lesson.owner() + "/" + lesson.repo(),
                in.data().botNames().get(lesson.botId()), lesson.category(), lesson.paths(), activated, lesson.usage(),
                lesson.reviewRequired(), figures.rate(beforeStats[2], beforeStats[3]),
                figures.rate(afterStats[2], afterStats[3]),
                fmt.ratio(beforeStats[1], beforeStats[0], 1), fmt.ratio(afterStats[1], afterStats[0], 1));
    }

    /** Reviews, matching findings, incorrect and judged feedback on them, for one lesson and window. */
    private long[] lessonStats(ActiveLesson lesson, Predicate<String> covered, Window window) {
        long[] stats = new long[4];
        for (ReviewFact review : in.data().reviews()) {
            if (!review.finalized() || !window.contains(review.createdAt())
                    || !Objects.equals(review.botId(), lesson.botId()) || !review.owner().equals(lesson.owner())
                    || !review.repo().equals(lesson.repo())) {
                continue;
            }
            stats[0]++;
            for (FindingFact finding : figures.findings(review)) {
                if ((lesson.category() != null && !lesson.category().equals(finding.category()))
                        || !covered.test(finding.path())) {
                    continue;
                }
                stats[1]++;
                for (FeedbackFact feedback : figures.feedback(finding)) {
                    if (judged(feedback.verdict())) {
                        stats[3]++;
                        if (feedback.verdict() == FeedbackVerdict.INCORRECT) {
                            stats[2]++;
                        }
                    }
                }
            }
        }
        return stats;
    }
}
