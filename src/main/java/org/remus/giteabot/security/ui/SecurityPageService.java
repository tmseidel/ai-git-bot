package org.remus.giteabot.security.ui;

import lombok.RequiredArgsConstructor;
import org.remus.giteabot.reviewui.ReviewUiViews.BotOption;
import org.remus.giteabot.security.entity.Vulnerability;
import org.remus.giteabot.security.ui.model.SecurityFacts.Dataset;
import org.remus.giteabot.security.ui.model.SecurityFacts.OccurrenceFact;
import org.remus.giteabot.security.ui.model.SecurityFacts.ScanFact;
import org.remus.giteabot.security.ui.model.SecurityFacts.VerdictFact;
import org.remus.giteabot.security.ui.model.SecurityFilterForm;
import org.remus.giteabot.security.ui.model.SecurityViews.BranchesView;
import org.remus.giteabot.security.ui.model.SecurityViews.CommitsView;
import org.remus.giteabot.security.ui.model.SecurityViews.DetailView;
import org.remus.giteabot.security.ui.model.SecurityViews.OverviewView;
import org.remus.giteabot.security.ui.model.SecurityViews.VulnerabilitiesView;
import org.springframework.context.MessageSource;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * The tabs of the Security page. Each tab reads the scans, figures, pull-request states and verdicts
 * of its scope and period once through {@link SecurityPageLoader} and computes its view with
 * {@link SecurityFigures}; only the selected tab is computed.
 */
@Service
@RequiredArgsConstructor
public class SecurityPageService {

    private final SecurityPageLoader loader;
    private final SecurityLinks securityLinks;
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
    public List<String> ecosystemOptions() {
        return loader.ecosystemOptions();
    }

    @Transactional(readOnly = true)
    public OverviewView overview(SecurityFilterForm filter, Locale locale) {
        Loaded loaded = load(filter, locale, false);
        List<OccurrenceFact> latest = loader.occurrences(filter, loaded.figures().latestScans().keySet());
        return loaded.figures().overview(latest, filter.effectiveBranch() != null);
    }

    @Transactional(readOnly = true)
    public BranchesView branches(SecurityFilterForm filter, Locale locale) {
        return load(filter, locale, true).figures().branchesView(filter.pageIndex(), filter.effectiveSize(),
                branch -> filter.with(Map.of("project", branch.latest().project(),
                        "branch", branch.latest().branch() == null ? "" : branch.latest().branch())));
    }

    @Transactional(readOnly = true)
    public CommitsView commits(SecurityFilterForm filter, Locale locale) {
        return load(filter, locale, true).figures().commitsView(filter.pageIndex(), filter.effectiveSize());
    }

    @Transactional(readOnly = true)
    public VulnerabilitiesView vulnerabilities(SecurityFilterForm filter, Locale locale) {
        Loaded loaded = load(filter, locale, true);
        List<OccurrenceFact> latest = loader.occurrences(filter, loaded.figures().latestScans().keySet());
        return loaded.figures().vulnerabilitiesView(latest, filter.pageIndex(), filter.effectiveSize());
    }

    @Transactional(readOnly = true)
    public DetailView detail(String primaryId, SecurityFilterForm filter, Locale locale) {
        Optional<Vulnerability> vulnerability = primaryId == null || primaryId.isBlank() || primaryId.length() > 128
                ? Optional.empty() : loader.vulnerability(primaryId.strip());
        if (vulnerability.isEmpty()) {
            return SecurityFigures.notFound(primaryId);
        }
        SecurityFilterForm.Window window = filter.window(clock.instant());
        // The detail is about one vulnerability: the finding filters do not apply to it.
        SecurityFilterForm scope = scopeOnly(filter);
        List<VerdictFact> verdicts = loader.verdictsOf(vulnerability.get().getId(), scope, window);
        Loaded loaded = load(scope, locale, true, verdicts);
        List<OccurrenceFact> findings = loader.occurrencesOf(vulnerability.get().getId(), scope, window);
        return loaded.figures().detail(vulnerability.get(), findings, verdicts);
    }

    // ------------------------------------------------------------------ helpers

    private record Loaded(Dataset data, SecurityFigures figures) {
    }

    private Loaded load(SecurityFilterForm filter, Locale locale, boolean withLinks) {
        return load(filter, locale, withLinks, List.of());
    }

    private Loaded load(SecurityFilterForm filter, Locale locale, boolean withLinks, List<VerdictFact> extra) {
        SecurityFilterForm.Window window = filter.window(clock.instant());
        Dataset data = loader.load(filter, window);
        SecurityLinks.Links links = SecurityLinks.Links.NONE;
        if (withLinks) {
            Set<Long> bots = new HashSet<>();
            data.scans().stream().map(ScanFact::botId).forEach(bots::add);
            extra.forEach(verdict -> bots.add(verdict.botId()));
            links = securityLinks.forBots(bots);
        }
        SecurityFigures.Texts texts = (key, args) -> messageSource.getMessage(key, args, key, locale);
        return new Loaded(data, new SecurityFigures(data, window, filter.includeClosed(), links, texts));
    }

    /** The filter without the finding filters (severity, ecosystem, search). */
    private static SecurityFilterForm scopeOnly(SecurityFilterForm filter) {
        SecurityFilterForm scope = new SecurityFilterForm();
        scope.setBot(filter.getBot());
        scope.setProject(filter.getProject());
        scope.setBranch(filter.getBranch());
        scope.setState(filter.getState());
        scope.setPeriod(filter.getPeriod());
        scope.setFrom(filter.getFrom());
        scope.setTo(filter.getTo());
        return scope;
    }

    static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
