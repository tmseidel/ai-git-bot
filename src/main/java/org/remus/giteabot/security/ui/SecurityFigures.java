package org.remus.giteabot.security.ui;

import org.remus.giteabot.prworkflow.cveimpact.CveImpactRecorder;
import org.remus.giteabot.reviewui.ReviewUiViews.PageOf;
import org.remus.giteabot.security.SecurityScanImportService;
import org.remus.giteabot.security.entity.Vulnerability;
import org.remus.giteabot.security.model.EvidenceLocation;
import org.remus.giteabot.security.model.EvidenceSide;
import org.remus.giteabot.security.model.ImpactClassification;
import org.remus.giteabot.security.model.VulnerabilitySeverity;
import org.remus.giteabot.security.ui.model.SecurityFacts.BranchKey;
import org.remus.giteabot.security.ui.model.SecurityFacts.Dataset;
import org.remus.giteabot.security.ui.model.SecurityFacts.OccurrenceFact;
import org.remus.giteabot.security.ui.model.SecurityFacts.PrState;
import org.remus.giteabot.security.ui.model.SecurityFacts.ScanFact;
import org.remus.giteabot.security.ui.model.SecurityFacts.SeverityCounts;
import org.remus.giteabot.security.ui.model.SecurityFacts.VerdictFact;
import org.remus.giteabot.security.ui.model.SecurityFilterForm;
import org.remus.giteabot.security.ui.model.SecurityViews.BranchRow;
import org.remus.giteabot.security.ui.model.SecurityViews.BranchesView;
import org.remus.giteabot.security.ui.model.SecurityViews.CommitRow;
import org.remus.giteabot.security.ui.model.SecurityViews.CommitsView;
import org.remus.giteabot.security.ui.model.SecurityViews.DetailView;
import org.remus.giteabot.security.ui.model.SecurityViews.Figures;
import org.remus.giteabot.security.ui.model.SecurityViews.Location;
import org.remus.giteabot.security.ui.model.SecurityViews.OverviewView;
import org.remus.giteabot.security.ui.model.SecurityViews.PresenceRow;
import org.remus.giteabot.security.ui.model.SecurityViews.PrLink;
import org.remus.giteabot.security.ui.model.SecurityViews.ScanHitRow;
import org.remus.giteabot.security.ui.model.SecurityViews.TopVulnerability;
import org.remus.giteabot.security.ui.model.SecurityViews.VerdictRow;
import org.remus.giteabot.security.ui.model.SecurityViews.VulnerabilitiesView;
import org.remus.giteabot.security.ui.model.SecurityViews.VulnerabilityRow;

import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;

/**
 * The figures of the Security page, computed from the loaded facts. The counting rules:
 * <ul>
 *   <li>Only pull-request head commits are scanned, so a branch is a pull request's head branch.</li>
 *   <li>A commit's figure is its latest scan; a branch's figure is that of its latest scanned commit.</li>
 *   <li>Unless closed pull requests are included, a branch counts only while the pull request of its
 *       latest scan is open, and a verdict only while its pull request is open.</li>
 * </ul>
 */
final class SecurityFigures {

    /** Branches drawn in the Overview chart: the ones with the most scanned commits. */
    static final int MAX_CHART_BRANCHES = 8;
    static final int TOP_VULNERABILITIES = 5;
    /** Scans listed on the vulnerability detail page. */
    static final int MAX_DETAIL_SCANS = 200;
    static final String CRITICAL_COLOR = "#7f1d1d";
    static final String HIGH_COLOR = "#dc3545";
    static final String MEDIUM_COLOR = "#e0a800";
    static final String LOW_COLOR = "#8c959f";
    static final String MITIGATED_COLOR = "#198754";
    static final String[] BRANCH_COLORS = {"#0d6efd", "#d63384", "#20c997", "#fd7e14", "#6f42c1", "#198754",
            "#0dcaf0", "#6c757d"};
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.ROOT)
            .withZone(ZoneOffset.UTC);
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.ROOT)
            .withZone(ZoneOffset.UTC);

    /** Message lookup for chart labels. */
    @FunctionalInterface
    interface Texts {
        String get(String key, Object... args);
    }

    /** A branch with its scans and, per commit, the latest scan, both oldest first. */
    record Branch(BranchKey key, List<ScanFact> scans, List<ScanFact> commits) {

        ScanFact latest() {
            return commits.getLast();
        }

        ScanFact previous() {
            return commits.size() > 1 ? commits.get(commits.size() - 2) : null;
        }
    }

    private final Dataset data;
    private final SecurityFilterForm.Window window;
    private final SecurityLinks.Links links;
    private final Texts texts;
    private final boolean includeClosed;
    private final List<Branch> branches;
    private final List<ScanFact> scans;
    private final List<VerdictFact> verdicts;

    SecurityFigures(Dataset data, SecurityFilterForm.Window window, boolean includeClosed, SecurityLinks.Links links,
                    Texts texts) {
        this.data = data;
        this.window = window;
        this.links = links;
        this.texts = texts;
        this.includeClosed = includeClosed;
        Map<BranchKey, List<ScanFact>> byBranch = new LinkedHashMap<>();
        for (ScanFact scan : data.scans()) {
            byBranch.computeIfAbsent(scan.branchKey(), key -> new ArrayList<>()).add(scan);
        }
        List<Branch> visible = new ArrayList<>();
        byBranch.forEach((key, branchScans) -> {
            Branch branch = new Branch(key, branchScans, latestPerCommit(branchScans));
            if (counts(state(branch.latest()))) {
                visible.add(branch);
            }
        });
        visible.sort(Comparator.comparing((Branch b) -> b.latest().receivedAt()).reversed()
                .thenComparing(b -> b.key().branch()));
        this.branches = visible;
        Set<BranchKey> keys = new HashSet<>();
        visible.forEach(branch -> keys.add(branch.key()));
        this.scans = data.scans().stream().filter(scan -> keys.contains(scan.branchKey())).toList();
        this.verdicts = data.verdicts().stream()
                .filter(verdict -> counts(data.prStates().getOrDefault(verdict.prKey(), PrState.OPEN))).toList();
    }

    List<Branch> branches() {
        return branches;
    }

    /** The latest scan of every visible branch, by scan id. */
    Map<Long, Branch> latestScans() {
        Map<Long, Branch> latest = new LinkedHashMap<>();
        branches.forEach(branch -> latest.put(branch.latest().id(), branch));
        return latest;
    }

    // ------------------------------------------------------------------ tabs

    OverviewView overview(List<OccurrenceFact> latestFindings, boolean singleBranch) {
        SeverityCounts total = SeverityCounts.NONE;
        Set<String> commits = new HashSet<>();
        Set<String> repositories = new HashSet<>();
        for (Branch branch : branches) {
            total = sum(total, counts(branch.latest()));
            branch.commits().forEach(scan -> commits.add(scan.commitKey()));
            repositories.add(branch.key().gitIntegrationId() + "/" + branch.key().owner() + "/" + branch.key().repo());
        }
        Map<ImpactClassification, Integer> byClass = new HashMap<>();
        verdicts.forEach(verdict -> byClass.merge(verdict.classification(), 1, Integer::sum));
        Map<String, Object> charts = new LinkedHashMap<>();
        charts.put("branchChart", singleBranch && branches.size() == 1 ? commitChart(branches.getFirst())
                : branchChart());
        charts.put("verdictChart", verdictChart());
        return new OverviewView(Figures.of(total), (int) latestFindings.stream()
                .map(OccurrenceFact::vulnerabilityId).distinct().count(), branches.size(), commits.size(),
                scans.size(), repositories.size(), byClass.getOrDefault(ImpactClassification.AFFECTED_BY_CHANGE, 0),
                byClass.getOrDefault(ImpactClassification.MITIGATED_BY_CHANGE, 0),
                byClass.getOrDefault(ImpactClassification.NEEDS_HUMAN, 0),
                byClass.getOrDefault(ImpactClassification.NOT_ANALYSED, 0),
                byClass.getOrDefault(ImpactClassification.NOT_AFFECTED, 0), top(latestFindings),
                singleBranch && branches.size() == 1, charts);
    }

    BranchesView branchesView(int pageIndex, int pageSize, Function<Branch, String> commitsQuery) {
        List<BranchRow> rows = new ArrayList<>();
        for (Branch branch : PageOf.slice(branches, pageIndex, pageSize)) {
            ScanFact latest = branch.latest();
            ScanFact previous = branch.previous();
            Integer delta = previous == null ? null : counts(latest).total() - counts(previous).total();
            rows.add(new BranchRow(latest.project(), latest.branch(), pr(latest), shortSha(latest.commitSha()),
                    latest.commitMatches(), Figures.of(counts(latest)), delta, branch.commits().size(),
                    TIME.format(latest.receivedAt()), tool(latest), commitsQuery.apply(branch)));
        }
        return new BranchesView(new PageOf<>(rows, pageIndex + 1, pageSize, branches.size()));
    }

    CommitsView commitsView(int pageIndex, int pageSize) {
        List<ScanFact> newestFirst = new ArrayList<>(scans);
        newestFirst.sort(Comparator.comparing(ScanFact::receivedAt).thenComparing(ScanFact::id).reversed());
        Set<String> seen = new HashSet<>();
        Map<Long, Boolean> superseded = new HashMap<>();
        for (ScanFact scan : newestFirst) {
            superseded.put(scan.id(), !seen.add(scan.commitKey()));
        }
        Map<Long, int[]> verdictCounts = new HashMap<>();
        for (VerdictFact verdict : verdicts) {
            int[] counts = verdictCounts.computeIfAbsent(verdict.outputId(), id -> new int[3]);
            switch (verdict.classification()) {
                case AFFECTED_BY_CHANGE -> counts[0]++;
                case MITIGATED_BY_CHANGE -> counts[1]++;
                case NEEDS_HUMAN -> counts[2]++;
                default -> {
                }
            }
        }
        List<CommitRow> rows = new ArrayList<>();
        for (ScanFact scan : PageOf.slice(newestFirst, pageIndex, pageSize)) {
            int[] counts = scan.outputId() == null ? new int[3]
                    : verdictCounts.getOrDefault(scan.outputId(), new int[3]);
            rows.add(new CommitRow(TIME.format(scan.receivedAt()), scan.project(), scan.branch(),
                    shortSha(scan.commitSha()), scan.commitMatches(), pr(scan), Figures.of(counts(scan)), counts[0],
                    counts[1], counts[2], tool(scan), scan.status(), scan.outputReference(),
                    scan.prNumber() == null ? null : "project=" + SecurityPageService.encode(scan.project())
                            + "&number=" + scan.prNumber(), superseded.get(scan.id())));
        }
        return new CommitsView(new PageOf<>(rows, pageIndex + 1, pageSize, newestFirst.size()));
    }

    VulnerabilitiesView vulnerabilitiesView(List<OccurrenceFact> latestFindings, int pageIndex, int pageSize) {
        Map<Long, Branch> latest = latestScans();
        Map<List<Object>, List<OccurrenceFact>> byLocation = new LinkedHashMap<>();
        for (OccurrenceFact finding : latestFindings) {
            byLocation.computeIfAbsent(List.of(finding.vulnerabilityId(), finding.manifestPath(),
                    finding.packageLabel(), Objects.toString(finding.installedVersion(), "")),
                    key -> new ArrayList<>()).add(finding);
        }
        Map<Long, int[]> verdictCounts = verdictCountsByVulnerability();
        List<VulnerabilityRow> all = new ArrayList<>();
        byLocation.forEach((key, findings) -> {
            OccurrenceFact first = findings.getFirst();
            Set<BranchKey> branchKeys = new HashSet<>();
            VulnerabilitySeverity severity = VulnerabilitySeverity.UNKNOWN;
            for (OccurrenceFact finding : findings) {
                Branch branch = latest.get(finding.scanId());
                if (branch != null) {
                    branchKeys.add(branch.key());
                }
                severity = VulnerabilitySeverity.max(severity, finding.severity());
            }
            Branch firstBranch = latest.get(first.scanId());
            int[] counts = verdictCounts.getOrDefault(first.vulnerabilityId(), new int[2]);
            all.add(new VulnerabilityRow(first.primaryId(), SecurityScanImportService.fromJson(first.aliasesJson()),
                    severity, first.packageLabel(), first.installedVersion(), fixedIn(first.fixedVersionsJson()),
                    location(firstBranch == null ? null : firstBranch.latest(), first.manifestPath()),
                    branchKeys.size(), counts[0], counts[1]));
        });
        all.sort(Comparator.comparingInt((VulnerabilityRow row) -> row.severity().rank()).reversed()
                .thenComparing(Comparator.comparingInt(VulnerabilityRow::branches).reversed())
                .thenComparing(VulnerabilityRow::primaryId).thenComparing(row -> row.location().path()));
        return new VulnerabilitiesView(new PageOf<>(PageOf.slice(all, pageIndex, pageSize), pageIndex + 1, pageSize,
                all.size()));
    }

    DetailView detail(Vulnerability vulnerability, List<OccurrenceFact> findings, List<VerdictFact> detailVerdicts) {
        Map<Long, OccurrenceFact> byScan = new HashMap<>();
        findings.forEach(finding -> byScan.putIfAbsent(finding.scanId(), finding));
        List<PresenceRow> presence = new ArrayList<>();
        for (Branch branch : branches) {
            OccurrenceFact finding = byScan.get(branch.latest().id());
            if (finding == null) {
                continue;
            }
            int withIt = (int) branch.commits().stream().filter(scan -> byScan.containsKey(scan.id())).count();
            ScanFact latest = branch.latest();
            presence.add(new PresenceRow(latest.project(), latest.branch(), pr(latest), shortSha(latest.commitSha()),
                    finding.packageLabel(), finding.installedVersion(), location(latest, finding.manifestPath()),
                    withIt, branch.commits().size()));
        }
        Map<Long, ScanFact> visibleScans = new HashMap<>();
        scans.forEach(scan -> visibleScans.put(scan.id(), scan));
        List<ScanFact> hits = byScan.keySet().stream().map(visibleScans::get).filter(Objects::nonNull)
                .sorted(Comparator.comparing(ScanFact::receivedAt).thenComparing(ScanFact::id).reversed()).toList();
        List<ScanHitRow> scanRows = hits.stream().limit(MAX_DETAIL_SCANS).map(scan -> {
            OccurrenceFact finding = byScan.get(scan.id());
            return new ScanHitRow(TIME.format(scan.receivedAt()), scan.project(), scan.branch(),
                    shortSha(scan.commitSha()), finding.installedVersion(), finding.manifestPath());
        }).toList();
        List<VerdictRow> verdictRows = detailVerdicts.stream()
                .filter(verdict -> counts(data.prStates().getOrDefault(verdict.prKey(), PrState.OPEN)))
                .filter(verdict -> verdict.classification() != ImpactClassification.NOT_ANALYSED)
                .map(this::verdictRow).toList();
        return new DetailView(true, vulnerability.getPrimaryId(), vulnerability.getTitle(), vulnerability.getSeverity(),
                cvss(vulnerability.getCvssScore()), vulnerability.getCvssVector(), day(vulnerability.getPublishedAt()),
                day(vulnerability.getFirstSeenAt()), day(vulnerability.getLastSeenAt()),
                SecurityScanImportService.fromJson(vulnerability.getAliasesJson()),
                SecurityScanImportService.fromJson(vulnerability.getReferencesJson()), presence, scanRows,
                hits.size() > MAX_DETAIL_SCANS, verdictRows);
    }

    static DetailView notFound(String primaryId) {
        return new DetailView(false, primaryId, null, null, null, null, null, null, null, List.of(), List.of(),
                List.of(), List.of(), false, List.of());
    }

    // ------------------------------------------------------------------ charts

    /** Absolute figures per branch over time: one line per branch, a point per scanned commit. */
    private Map<String, Object> branchChart() {
        List<Branch> drawn = branches.stream()
                .sorted(Comparator.comparingInt((Branch b) -> b.commits().size()).reversed()
                        .thenComparing(b -> b.latest().receivedAt(), Comparator.reverseOrder()))
                .limit(MAX_CHART_BRANCHES).toList();
        // One label per scan time (to the minute) of a drawn commit, so commits of one day stay apart.
        TreeSet<String> times = new TreeSet<>();
        drawn.forEach(branch -> branch.commits().forEach(scan -> times.add(TIME.format(scan.receivedAt()))));
        List<String> labels = new ArrayList<>(times);
        List<Map<String, Object>> series = new ArrayList<>();
        int color = 0;
        for (Branch branch : drawn) {
            Map<String, Double> byTime = new HashMap<>();
            branch.commits().forEach(scan -> byTime.put(TIME.format(scan.receivedAt()), (double) counts(scan).total()));
            List<Double> values = labels.stream().map(byTime::get).toList();
            series.add(series(branchLabel(branch), values, BRANCH_COLORS[color++ % BRANCH_COLORS.length], "line"));
        }
        return chart("line", labels, series, texts.get("security.chart.findings"));
    }

    /** One branch: its scanned commits, stacked by severity. */
    private Map<String, Object> commitChart(Branch branch) {
        List<String> labels = new ArrayList<>();
        List<Double> critical = new ArrayList<>();
        List<Double> high = new ArrayList<>();
        List<Double> medium = new ArrayList<>();
        List<Double> low = new ArrayList<>();
        for (ScanFact scan : branch.commits()) {
            SeverityCounts counts = counts(scan);
            labels.add(shortSha(scan.commitSha()) + " · " + DAY.format(scan.receivedAt()));
            critical.add((double) counts.critical());
            high.add((double) counts.high());
            medium.add((double) counts.medium());
            low.add((double) (counts.low() + counts.unknown()));
        }
        return chart("stacked", labels, List.of(
                series(texts.get("security.severity.CRITICAL"), critical, CRITICAL_COLOR, "bar"),
                series(texts.get("security.severity.HIGH"), high, HIGH_COLOR, "bar"),
                series(texts.get("security.severity.MEDIUM"), medium, MEDIUM_COLOR, "bar"),
                series(texts.get("security.severity.lowAndUnknown"), low, LOW_COLOR, "bar")),
                texts.get("security.chart.findings"));
    }

    /** Affected, mitigated and needs-review verdicts per week (UTC, weeks starting on Monday). */
    private Map<String, Object> verdictChart() {
        List<Instant> weeks = new ArrayList<>();
        Instant week = window.from().atZone(ZoneOffset.UTC).truncatedTo(ChronoUnit.DAYS)
                .with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).toInstant();
        while (week.isBefore(window.to())) {
            weeks.add(week);
            week = week.plus(7, ChronoUnit.DAYS);
        }
        double[][] counts = new double[3][weeks.size()];
        for (VerdictFact verdict : verdicts) {
            int row = switch (verdict.classification()) {
                case AFFECTED_BY_CHANGE -> 0;
                case MITIGATED_BY_CHANGE -> 1;
                case NEEDS_HUMAN -> 2;
                default -> -1;
            };
            int bucket = bucket(weeks, verdict.createdAt());
            if (row >= 0 && bucket >= 0) {
                counts[row][bucket]++;
            }
        }
        List<String> labels = weeks.stream().map(DAY::format).toList();
        return chart("stacked", labels, List.of(
                series(texts.get("security.verdict.AFFECTED_BY_CHANGE"), list(counts[0]), HIGH_COLOR, "bar"),
                series(texts.get("security.verdict.MITIGATED_BY_CHANGE"), list(counts[1]), MITIGATED_COLOR, "bar"),
                series(texts.get("security.verdict.NEEDS_HUMAN"), list(counts[2]), MEDIUM_COLOR, "bar")),
                texts.get("security.chart.verdicts"));
    }

    private static int bucket(List<Instant> weeks, Instant at) {
        for (int i = weeks.size() - 1; i >= 0; i--) {
            if (!at.isBefore(weeks.get(i))) {
                return i;
            }
        }
        return -1;
    }

    private static List<Double> list(double[] values) {
        List<Double> list = new ArrayList<>(values.length);
        for (double value : values) {
            list.add(value);
        }
        return list;
    }

    private static Map<String, Object> chart(String kind, List<String> labels, List<Map<String, Object>> series,
                                             String yTitle) {
        Map<String, Object> chart = new LinkedHashMap<>();
        chart.put("kind", kind);
        chart.put("labels", labels);
        chart.put("series", series);
        chart.put("yTitle", yTitle);
        chart.put("integer", true);
        return chart;
    }

    private static Map<String, Object> series(String label, List<Double> data, String color, String type) {
        Map<String, Object> series = new LinkedHashMap<>();
        series.put("label", label);
        series.put("data", data);
        series.put("color", color);
        series.put("type", type);
        series.put("axis", "y");
        return series;
    }

    // ------------------------------------------------------------------ helpers

    private List<TopVulnerability> top(List<OccurrenceFact> latestFindings) {
        Map<Long, Branch> latest = latestScans();
        Map<Long, List<OccurrenceFact>> byVulnerability = new LinkedHashMap<>();
        for (OccurrenceFact finding : latestFindings) {
            if (finding.severity() == VulnerabilitySeverity.CRITICAL || finding.severity() == VulnerabilitySeverity.HIGH) {
                byVulnerability.computeIfAbsent(finding.vulnerabilityId(), id -> new ArrayList<>()).add(finding);
            }
        }
        List<TopVulnerability> top = new ArrayList<>();
        byVulnerability.forEach((id, findings) -> {
            Set<BranchKey> keys = new HashSet<>();
            VulnerabilitySeverity severity = VulnerabilitySeverity.UNKNOWN;
            for (OccurrenceFact finding : findings) {
                Branch branch = latest.get(finding.scanId());
                if (branch != null) {
                    keys.add(branch.key());
                }
                severity = VulnerabilitySeverity.max(severity, finding.severity());
            }
            OccurrenceFact first = findings.getFirst();
            top.add(new TopVulnerability(first.primaryId(), severity, first.packageLabel(), first.installedVersion(),
                    fixedIn(first.fixedVersionsJson()), keys.size()));
        });
        top.sort(Comparator.comparingInt((TopVulnerability t) -> t.severity().rank()).reversed()
                .thenComparing(Comparator.comparingInt(TopVulnerability::branches).reversed())
                .thenComparing(TopVulnerability::primaryId));
        return top.stream().limit(TOP_VULNERABILITIES).toList();
    }

    private Map<Long, int[]> verdictCountsByVulnerability() {
        Map<Long, int[]> counts = new HashMap<>();
        for (VerdictFact verdict : verdicts) {
            int[] pair = counts.computeIfAbsent(verdict.vulnerabilityId(), id -> new int[2]);
            if (verdict.classification() == ImpactClassification.AFFECTED_BY_CHANGE) {
                pair[0]++;
            } else if (verdict.classification() == ImpactClassification.MITIGATED_BY_CHANGE) {
                pair[1]++;
            }
        }
        return counts;
    }

    private VerdictRow verdictRow(VerdictFact verdict) {
        List<Location> evidence = new ArrayList<>();
        for (EvidenceLocation location : CveImpactRecorder.evidenceFromJson(verdict.evidenceJson())) {
            String url = location.side() == EvidenceSide.BASE ? null : links.file(verdict.botId(), verdict.owner(),
                    verdict.repo(), verdict.commitSha(), location.path(), location.line() > 0 ? location.line() : null);
            evidence.add(new Location(location.label(), url));
        }
        return new VerdictRow(verdict.reference(), verdict.classification(), verdict.decidedBy(),
                verdict.owner() + "/" + verdict.repo(), new PrLink(verdict.prNumber(),
                links.pullRequest(verdict.botId(), verdict.owner(), verdict.repo(), verdict.prNumber()),
                data.prStates().getOrDefault(verdict.prKey(), PrState.OPEN)), verdict.branch(),
                shortSha(verdict.commitSha()), TIME.format(verdict.createdAt()), verdict.reasoning(), evidence);
    }

    private Location location(ScanFact scan, String path) {
        return new Location(path, scan == null ? null
                : links.file(scan.botId(), scan.owner(), scan.repo(), scan.commitSha(), path, null));
    }

    private PrLink pr(ScanFact scan) {
        return scan.prNumber() == null ? null : new PrLink(scan.prNumber(),
                links.pullRequest(scan.botId(), scan.owner(), scan.repo(), scan.prNumber()), state(scan));
    }

    private PrState state(ScanFact scan) {
        return data.prStates().getOrDefault(scan.prKey(), PrState.OPEN);
    }

    private boolean counts(PrState state) {
        return includeClosed || state == null || state == PrState.OPEN;
    }

    private SeverityCounts counts(ScanFact scan) {
        return data.counts().getOrDefault(scan.id(), SeverityCounts.NONE);
    }

    private static List<ScanFact> latestPerCommit(List<ScanFact> scans) {
        LinkedHashMap<String, ScanFact> latest = new LinkedHashMap<>();
        for (ScanFact scan : scans) {
            latest.remove(scan.commitKey());
            latest.put(scan.commitKey(), scan);
        }
        return new ArrayList<>(latest.values());
    }

    private static String branchLabel(Branch branch) {
        ScanFact latest = branch.latest();
        return latest.repo() + ":" + (latest.branch() == null ? "?" : latest.branch());
    }

    private static String tool(ScanFact scan) {
        if (scan.toolName() == null) {
            return null;
        }
        return scan.toolVersion() == null ? scan.toolName() : scan.toolName() + " " + scan.toolVersion();
    }

    static String shortSha(String sha) {
        return sha == null ? null : sha.length() > 7 ? sha.substring(0, 7) : sha;
    }

    static String fixedIn(String json) {
        List<String> versions = SecurityScanImportService.fromJson(json);
        return versions.isEmpty() ? null : String.join(", ", versions);
    }

    private static String cvss(BigDecimal score) {
        return score == null ? null : score.stripTrailingZeros().scale() <= 0
                ? score.setScale(1).toPlainString() : score.toPlainString();
    }

    private static String day(Instant instant) {
        return instant == null ? null : DAY.format(instant);
    }

    private static SeverityCounts sum(SeverityCounts a, SeverityCounts b) {
        return new SeverityCounts(a.critical() + b.critical(), a.high() + b.high(), a.medium() + b.medium(),
                a.low() + b.low(), a.unknown() + b.unknown());
    }
}
