package org.remus.giteabot.reviewquality;

import lombok.RequiredArgsConstructor;
import org.remus.giteabot.config.ReviewQualityProperties;
import org.remus.giteabot.reviewquality.ReviewQualityLoader.ActiveLesson;
import org.remus.giteabot.reviewquality.ReviewQualityLoader.Scope;
import org.remus.giteabot.reviewquality.entity.ReviewQualitySettings;
import org.remus.giteabot.reviewquality.model.ReviewQualityFacts;
import org.remus.giteabot.reviewquality.model.ReviewQualityFacts.PrKey;
import org.remus.giteabot.reviewquality.model.ReviewQualityFilterForm;
import org.remus.giteabot.reviewquality.model.ReviewQualityFilterForm.Window;
import org.remus.giteabot.reviewquality.model.ReviewQualityViews.AccuracyView;
import org.remus.giteabot.reviewquality.model.ReviewQualityViews.AuthorsView;
import org.remus.giteabot.reviewquality.model.ReviewQualityViews.CostView;
import org.remus.giteabot.reviewquality.model.ReviewQualityViews.OverviewView;
import org.remus.giteabot.reviewquality.model.ReviewQualityViews.PrsView;
import org.remus.giteabot.reviewquality.model.ReviewQualityViews.RepositoriesView;
import org.remus.giteabot.reviewquality.model.ReviewQualityViews.TopicsView;
import org.remus.giteabot.reviewui.ReviewUiViews.BotOption;
import org.springframework.context.MessageSource;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Locale;

/**
 * The tabs of the Review quality page. Each tab reads the facts of its period (and the comparison
 * period) once through {@link ReviewQualityLoader}, indexes them in {@link ReviewQualityFigures} and
 * aggregates them with that tab's calculator ({@link OverviewTab}, {@link CostTab}, ...); only the
 * selected tab is computed.
 */
@Service
@RequiredArgsConstructor
public class ReviewQualityService {

    /** Oldest lesson activation the before/after comparison reads back to. */
    static final int MAX_LESSON_LOOKBACK_DAYS = 730;

    private final ReviewQualityLoader loader;
    private final ReviewQualitySettingsService settingsService;
    private final ReviewQualityProperties properties;
    private final MessageSource messageSource;
    private final Clock clock = Clock.systemUTC();

    @Transactional(readOnly = true)
    public List<BotOption> botOptions() {
        return loader.botOptions().entrySet().stream().map(entry -> new BotOption(entry.getKey(), entry.getValue()))
                .sorted((a, b) -> a.name().compareToIgnoreCase(b.name())).toList();
    }

    @Transactional(readOnly = true)
    public List<String> projectOptions() {
        return loader.projectOptions();
    }

    @Transactional(readOnly = true)
    public OverviewView overview(ReviewQualityFilterForm filter, Locale locale) {
        return new OverviewTab(figures(filter, locale, null)).view();
    }

    @Transactional(readOnly = true)
    public PrsView prs(ReviewQualityFilterForm filter, Locale locale) {
        return new PullRequestsTab(figures(filter, locale, null)).view(filter.pageIndex(), filter.effectiveSize(),
                ReviewQualityService::reviewsQuery);
    }

    @Transactional(readOnly = true)
    public RepositoriesView repositories(ReviewQualityFilterForm filter, Locale locale) {
        return new RepositoriesTab(figures(filter, locale, null)).view(filter.pageIndex(), filter.effectiveSize(),
                project -> "project=" + encode(project));
    }

    @Transactional(readOnly = true)
    public AuthorsView authors(ReviewQualityFilterForm filter, Locale locale) {
        int minPrs = properties.effectiveAuthorMinPrs();
        if (!properties.isAuthorMetrics()) {
            return new AuthorsTab(new ReviewQualityFigures(emptyInputs(filter), texts(locale), locale))
                    .view(false, minPrs, filter.pageIndex(), filter.effectiveSize());
        }
        return new AuthorsTab(figures(filter, locale, null)).view(true, minPrs, filter.pageIndex(),
                filter.effectiveSize());
    }

    @Transactional(readOnly = true)
    public TopicsView topics(ReviewQualityFilterForm filter, Locale locale) {
        return new TopicsTab(figures(filter, locale, null)).view(filter.effectiveDepth(), filter.pageIndex(),
                filter.effectiveSize());
    }

    @Transactional(readOnly = true)
    public AccuracyView accuracy(ReviewQualityFilterForm filter, Locale locale) {
        List<ActiveLesson> lessons = loader.activeLessons(Scope.of(filter));
        Instant floor = clock.instant().minus(MAX_LESSON_LOOKBACK_DAYS, ChronoUnit.DAYS);
        Instant earliest = lessons.stream().map(ActiveLesson::activatedAt)
                .map(at -> at.minus(AccuracyTab.LESSON_WINDOW_DAYS, ChronoUnit.DAYS))
                .filter(at -> at.isAfter(floor)).min(Instant::compareTo).orElse(null);
        return new AccuracyTab(figures(filter, locale, earliest)).view(lessons, filter.pageIndex(),
                filter.effectiveSize(), category -> "category=" + encode(category) + "&uncited=true"
                        + scopeQuery(filter));
    }

    @Transactional(readOnly = true)
    public CostView cost(ReviewQualityFilterForm filter, Locale locale) {
        return new CostTab(figures(filter, locale, null)).view();
    }

    public int minSample() {
        return properties.effectiveMinSample();
    }

    @Transactional(readOnly = true)
    public ReviewQualitySettings assumptions() {
        return settingsService.current();
    }

    // ------------------------------------------------------------------ helpers

    private ReviewQualityFigures figures(ReviewQualityFilterForm filter, Locale locale, Instant alsoSince) {
        Instant now = clock.instant();
        Window window = filter.window(now);
        Window comparison = filter.comparison(window);
        Instant since = comparison != null ? comparison.from() : window.from();
        if (alsoSince != null && alsoSince.isBefore(since)) {
            since = alsoSince;
        }
        ReviewQualityFigures.Inputs inputs = new ReviewQualityFigures.Inputs(
                loader.load(Scope.of(filter), since), window, comparison, filter.severities(), filter.monthly(),
                properties.effectiveMinSample(), settingsService.current(), now);
        return new ReviewQualityFigures(inputs, texts(locale), locale);
    }

    private ReviewQualityFigures.Inputs emptyInputs(ReviewQualityFilterForm filter) {
        Instant now = clock.instant();
        Window window = filter.window(now);
        return new ReviewQualityFigures.Inputs(new ReviewQualityFacts.Dataset(List.of(), java.util.Map.of(),
                List.of(), List.of(), java.util.Map.of(), List.of(), java.util.Map.of(),
                loaderSince()), window, null, filter.severities(), filter.monthly(), properties.effectiveMinSample(),
                settingsService.current(), now);
    }

    private ReviewQualityFacts.DataSince loaderSince() {
        return new ReviewQualityFacts.DataSince(null, null, null, null, null);
    }

    private ReviewQualityFigures.Texts texts(Locale locale) {
        return (key, args) -> messageSource.getMessage(key, args, key, locale);
    }

    /** The Reviews page filtered to one pull request. */
    static String reviewsQuery(PrKey key) {
        return "project=" + encode(key.project()) + "&number=" + key.number()
                + "&bot=" + key.botId();
    }

    private static String scopeQuery(ReviewQualityFilterForm filter) {
        StringBuilder query = new StringBuilder();
        if (filter.getBot() != null) {
            query.append("&bot=").append(filter.getBot());
        }
        if (filter.getProject() != null && !filter.getProject().isBlank()) {
            query.append("&project=").append(encode(filter.getProject().trim()));
        }
        return query.toString();
    }

    static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
