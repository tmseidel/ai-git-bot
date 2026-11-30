package org.remus.giteabot.reviewquality;

import org.remus.giteabot.learning.feedback.FeedbackVerdict;
import org.remus.giteabot.review.structured.ReviewSeverity;
import org.remus.giteabot.reviewquality.ReviewQualityFacts.Dataset;
import org.remus.giteabot.reviewquality.ReviewQualityFacts.FeedbackFact;
import org.remus.giteabot.reviewquality.ReviewQualityFacts.FindingFact;
import org.remus.giteabot.reviewquality.ReviewQualityFacts.OutcomeFact;
import org.remus.giteabot.reviewquality.ReviewQualityFacts.PrKey;
import org.remus.giteabot.reviewquality.ReviewQualityFacts.ReviewFact;
import org.remus.giteabot.reviewquality.ReviewQualityFacts.RunUsage;
import org.remus.giteabot.reviewquality.ReviewQualityFilterForm.Window;
import org.remus.giteabot.reviewquality.ReviewQualityViews.Counts;
import org.remus.giteabot.reviewquality.ReviewQualityViews.Kpi;
import org.remus.giteabot.reviewquality.ReviewQualityViews.Rate;
import org.remus.giteabot.reviewquality.ReviewQualityViews.Sparkline;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * The facts of one Review quality page, indexed once, and the figures every tab shares. Pure: no
 * database, no clock — so every counting rule can be tested with plain data. Each tab of the page
 * ({@link OverviewTab}, {@link PullRequestsTab}, {@link RepositoriesTab}, {@link AuthorsTab},
 * {@link TopicsTab}, {@link AccuracyTab}, {@link CostTab}) aggregates its view from these figures.
 *
 * <p>Counting rules: only finalized agentic reviews count (failed, cancelled and abandoned runs
 * only appear in "Review conclusions"); withdrawn findings never count. A pull request belongs to the
 * period of its first finalized review, and finding figures use that first review, so a pull request
 * reviewed five times weighs as much as one reviewed once. Feedback counts the effective record per
 * actor and target. A rate is only shown when it rests on at least the minimum sample.</p>
 */
final class ReviewQualityFigures {

    /** Message lookup of the request's locale. */
    interface Texts {
        String get(String key, Object... args);
    }

    record Inputs(Dataset data, Window window, Window comparison, Set<ReviewSeverity> severities, boolean monthly,
                  int minSample, ReviewQualitySettings settings, Instant now) {
    }

    /** What the page knows about one pull request reviewed in a period. */
    record PrStats(PrKey key, List<ReviewFact> reviews, Counts first, Counts last, Integer resolved,
                   Integer persisting, Integer added, int firstFindings, Integer roundsToClean,
                   OutcomeFact outcome, boolean blockersAtMerge) {

        ReviewFact firstReview() {
            return reviews.getFirst();
        }

        ReviewFact lastReview() {
            return reviews.getLast();
        }

        int rounds() {
            return reviews.size();
        }

        boolean resolvable() {
            return resolved != null;
        }
    }

    /** Cost of a set of runs: the stored money of priced usage, and the tokens of unpriced usage. */
    record Cost(double money, long pricedTokens, long unpricedTokens) {

        static final Cost NONE = new Cost(0, 0, 0);

        Cost plus(Cost other) {
            return new Cost(money + other.money, pricedTokens + other.pricedTokens,
                    unpricedTokens + other.unpricedTokens);
        }

        long tokens() {
            return pricedTokens + unpricedTokens;
        }
    }

    private final Inputs in;
    private final Texts texts;
    private final ReviewQualityFormats fmt;
    private final Map<Long, List<FindingFact>> findingsByReview = new HashMap<>();
    private final Map<Long, List<FeedbackFact>> feedbackByFinding = new HashMap<>();
    private final Map<PrKey, List<ReviewFact>> finalizedByPr = new LinkedHashMap<>();
    private final Map<Window, List<PrStats>> prsByWindow = new HashMap<>();

    ReviewQualityFigures(Inputs in, Texts texts, Locale locale) {
        this.in = in;
        this.texts = texts;
        this.fmt = new ReviewQualityFormats(locale);
        for (FindingFact finding : in.data().findings()) {
            if (in.severities().contains(finding.severity())) {
                findingsByReview.computeIfAbsent(finding.reviewId(), id -> new ArrayList<>()).add(finding);
            }
        }
        for (FeedbackFact feedback : in.data().feedback()) {
            if (feedback.findingId() != null) {
                feedbackByFinding.computeIfAbsent(feedback.findingId(), id -> new ArrayList<>()).add(feedback);
            }
        }
        for (ReviewFact review : in.data().reviews()) {
            if (review.finalized()) {
                finalizedByPr.computeIfAbsent(review.pr(), key -> new ArrayList<>()).add(review);
            }
        }
        finalizedByPr.values().forEach(list -> list.sort(Comparator.comparing(ReviewFact::createdAt)
                .thenComparingLong(ReviewFact::outputId)));
    }

    Inputs inputs() {
        return in;
    }

    Texts texts() {
        return texts;
    }

    ReviewQualityFormats fmt() {
        return fmt;
    }

    /** The counted findings (selected severities) of one review. */
    List<FindingFact> findings(ReviewFact review) {
        return findingsByReview.getOrDefault(review.reviewId(), List.of());
    }

    /** The feedback on one finding. */
    List<FeedbackFact> feedback(FindingFact finding) {
        return feedbackByFinding.getOrDefault(finding.id(), List.of());
    }

    // ================================================================== pull requests

    /** Pull requests whose first finalized review falls into {@code window}, with all their reviews. */
    List<PrStats> prs(Window window) {
        return prsByWindow.computeIfAbsent(window, w -> {
            List<PrStats> prs = new ArrayList<>();
            finalizedByPr.forEach((key, reviews) -> {
                Instant first = in.data().firstFinalized().getOrDefault(key, reviews.getFirst().createdAt());
                if (w.contains(first) && !reviews.getFirst().createdAt().isAfter(first)) {
                    prs.add(stats(key, reviews));
                }
            });
            prs.sort(Comparator.comparing(PrStats::firstReview, Comparator.comparing(ReviewFact::createdAt)));
            return prs;
        });
    }

    private PrStats stats(PrKey key, List<ReviewFact> reviews) {
        ReviewFact first = reviews.getFirst();
        ReviewFact last = reviews.getLast();
        Counts firstCounts = counts(first);
        Counts lastCounts = counts(last);
        Integer resolved = null;
        Integer persisting = null;
        Integer added = null;
        boolean resolvable = reviews.size() >= 2
                && reviews.subList(1, reviews.size()).stream().allMatch(ReviewFact::fingerprinted);
        if (resolvable) {
            Set<Long> firstChains = chainsOf(first);
            List<FindingFact> lastFindings = findings(last);
            int continued = (int) lastFindings.stream().filter(finding -> firstChains.contains(finding.chain())).count();
            persisting = continued;
            resolved = firstChains.size() - continued;
            added = lastFindings.size() - continued;
        }
        Integer roundsToClean = null;
        if (firstCounts.blocker() > 0) {
            for (int round = 1; round < reviews.size(); round++) {
                if (counts(reviews.get(round)).blocker() == 0) {
                    roundsToClean = round + 1;
                    break;
                }
            }
        }
        OutcomeFact outcome = in.data().outcomes().get(key);
        boolean blockersAtMerge = false;
        if (outcome != null && outcome.state() == PrOutcome.State.MERGED && outcome.closedAt() != null) {
            ReviewFact lastBeforeMerge = null;
            for (ReviewFact review : reviews) {
                if (!review.createdAt().isAfter(outcome.closedAt())) {
                    lastBeforeMerge = review;
                }
            }
            blockersAtMerge = lastBeforeMerge != null && counts(lastBeforeMerge).blocker() > 0;
        }
        return new PrStats(key, reviews, firstCounts, lastCounts, resolved, persisting, added,
                firstCounts.total(), roundsToClean, outcome, blockersAtMerge);
    }

    Counts counts(ReviewFact review) {
        int[] counts = new int[3];
        for (FindingFact finding : findings(review)) {
            counts[finding.severity().ordinal()]++;
        }
        return new Counts(counts[0], counts[1], counts[2]);
    }

    Set<Long> chainsOf(ReviewFact review) {
        return findings(review).stream().map(FindingFact::chain).collect(Collectors.toSet());
    }

    List<ReviewFact> finalizedIn(Window window) {
        return in.data().reviews().stream().filter(review -> review.finalized() && window.contains(review.createdAt()))
                .toList();
    }

    List<FindingFact> findingsOf(Collection<ReviewFact> reviews) {
        List<FindingFact> findings = new ArrayList<>();
        for (ReviewFact review : reviews) {
            findings.addAll(findings(review));
        }
        return findings;
    }

    // ================================================================== rates

    Rate resolvedShare(List<PrStats> prs) {
        long resolved = 0;
        long first = 0;
        for (PrStats stats : prs) {
            if (stats.resolvable()) {
                resolved += stats.resolved();
                first += stats.resolved() + stats.persisting();
            }
        }
        return rate(resolved, first);
    }

    /** useful ÷ (useful + incorrect + irrelevant) over the feedback on {@code findings}. */
    Rate precision(Collection<FindingFact> findings) {
        long useful = 0;
        long judged = 0;
        for (FindingFact finding : findings) {
            for (FeedbackFact feedback : feedback(finding)) {
                if (judged(feedback.verdict())) {
                    judged++;
                    if (feedback.verdict() == FeedbackVerdict.USEFUL) {
                        useful++;
                    }
                }
            }
        }
        return rate(useful, judged);
    }

    /** Findings with any feedback ÷ findings. */
    Rate coverage(Collection<FindingFact> findings) {
        long withFeedback = findings.stream().filter(finding -> feedbackByFinding.containsKey(finding.id())).count();
        return rate(withFeedback, findings.size());
    }

    /** Whether a verdict takes part in precision: needs-improvement is feedback but no judgement. */
    static boolean judged(FeedbackVerdict verdict) {
        return verdict == FeedbackVerdict.USEFUL || verdict == FeedbackVerdict.INCORRECT
                || verdict == FeedbackVerdict.IRRELEVANT;
    }

    Rate rate(long numerator, long denominator) {
        return new Rate(numerator, denominator, denominator >= in.minSample());
    }

    Kpi rateKpi(String label, String hint, Rate now, Rate before, boolean lowerIsBetter, String detailKey,
                Object[] detailArgs) {
        String delta = null;
        String tone = "secondary";
        if (before != null && now.percent() != null && before.percent() != null) {
            int change = now.percent() - before.percent();
            delta = texts.get(change < 0 ? "reviewQuality.delta.downPoints" : "reviewQuality.delta.upPoints",
                    Math.abs(change));
            boolean better = lowerIsBetter ? change < 0 : change > 0;
            tone = change == 0 ? "secondary" : better ? "success" : "danger";
        }
        return new Kpi(label, now.text(), detailKey, detailArgs, delta, tone, hint, now.counts());
    }

    // ================================================================== cost

    List<RunUsage> runsIn(Window window) {
        return in.data().runs().stream().filter(run -> window.contains(run.startedAt())).toList();
    }

    Cost cost(RunUsage run) {
        return new Cost(run.cost(), run.pricedTokens(), run.unpricedTokens());
    }

    Cost total(List<RunUsage> runs) {
        Cost total = Cost.NONE;
        for (RunUsage run : runs) {
            total = total.plus(cost(run));
        }
        return total;
    }

    /** Whether cost is shown as money: as soon as anything is priced. */
    static boolean money(Cost cost) {
        return cost.pricedTokens() > 0;
    }

    /** The cost divided by {@code count}: money when anything is priced, tokens otherwise. */
    String costText(Cost cost, long count) {
        if (count <= 0) {
            return "–";
        }
        if (money(cost)) {
            return fmt.money(cost.money() / count, in.settings().getCurrency());
        }
        return texts.get("reviewQuality.tokens", fmt.compact(Math.round((double) cost.tokens() / count)));
    }

    // ================================================================== buckets

    /** The weeks or months of {@code window}, as their start instants. */
    List<Instant> buckets(Window window) {
        List<Instant> buckets = new ArrayList<>();
        Instant start = floor(window.from());
        while (start.isBefore(window.to())) {
            buckets.add(start);
            LocalDate date = LocalDate.ofInstant(start, ZoneOffset.UTC);
            start = (in.monthly() ? date.plusMonths(1) : date.plusWeeks(1)).atStartOfDay(ZoneOffset.UTC).toInstant();
        }
        return buckets;
    }

    private Instant floor(Instant instant) {
        LocalDate date = LocalDate.ofInstant(instant, ZoneOffset.UTC);
        LocalDate start = in.monthly() ? date.withDayOfMonth(1)
                : date.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
        return start.atStartOfDay(ZoneOffset.UTC).toInstant();
    }

    int bucketIndex(List<Instant> buckets, Instant instant) {
        if (instant == null || buckets.isEmpty()) {
            return -1;
        }
        return buckets.indexOf(floor(instant));
    }

    List<String> labels(List<Instant> buckets) {
        return buckets.stream().map(start -> {
            LocalDate date = LocalDate.ofInstant(start, ZoneOffset.UTC);
            return in.monthly() ? date.toString().substring(0, 7) : date.toString();
        }).toList();
    }

    /** Findings per pull request (first review) per bucket, as a sparkline. */
    Sparkline trend(List<PrStats> prs, List<Instant> buckets) {
        double[] sums = new double[buckets.size()];
        long[] counts = new long[buckets.size()];
        for (PrStats stats : prs) {
            int bucket = bucketIndex(buckets, stats.firstReview().createdAt());
            if (bucket >= 0) {
                sums[bucket] += stats.first().total();
                counts[bucket]++;
            }
        }
        List<double[]> points = new ArrayList<>();
        for (int b = 0; b < buckets.size(); b++) {
            if (counts[b] > 0) {
                points.add(new double[]{b, sums[b] / counts[b]});
            }
        }
        if (points.size() < 2) {
            return null;
        }
        double min = points.stream().mapToDouble(p -> p[1]).min().orElse(0);
        double max = points.stream().mapToDouble(p -> p[1]).max().orElse(0);
        double span = max - min == 0 ? 1 : max - min;
        int last = Math.max(1, buckets.size() - 1);
        String svg = points.stream().map(p -> String.format(Locale.ROOT, "%.1f,%.1f",
                        p[0] / last * Sparkline.WIDTH, Sparkline.HEIGHT - 2 - (p[1] - min) / span * (Sparkline.HEIGHT - 4)))
                .collect(Collectors.joining(" "));
        return new Sparkline(svg, points.getLast()[1] < points.getFirst()[1]);
    }

    // ================================================================== paging

    static <T> List<T> page(List<T> rows, int pageIndex, int pageSize) {
        int from = Math.min(rows.size(), pageIndex * pageSize);
        return rows.subList(from, Math.min(rows.size(), from + pageSize));
    }
}
