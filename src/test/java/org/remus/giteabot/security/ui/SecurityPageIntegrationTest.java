package org.remus.giteabot.security.ui;

import jakarta.persistence.EntityManagerFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.remus.giteabot.database.PreparedStatementCounter;
import org.remus.giteabot.review.structured.WorkflowOutputRepository;
import org.remus.giteabot.review.structured.entity.WorkflowOutput;
import org.remus.giteabot.reviewquality.PrOutcomeRepository;
import org.remus.giteabot.reviewquality.entity.PrOutcome;
import org.remus.giteabot.security.CveImpactEntryRepository;
import org.remus.giteabot.security.SecurityScanImportService;
import org.remus.giteabot.security.SecurityScanRepository;
import org.remus.giteabot.security.VulnerabilityOccurrenceRepository;
import org.remus.giteabot.security.entity.CveImpactEntry;
import org.remus.giteabot.security.entity.SecurityScan;
import org.remus.giteabot.security.entity.VulnerabilityOccurrence;
import org.remus.giteabot.security.model.ImpactClassification;
import org.remus.giteabot.security.model.ImpactDecider;
import org.remus.giteabot.security.model.ParsedScanReport;
import org.remus.giteabot.security.model.ReportFormat;
import org.remus.giteabot.security.model.ScanFinding;
import org.remus.giteabot.security.model.ScanImportRequest;
import org.remus.giteabot.security.model.VulnerabilitySeverity;
import org.remus.giteabot.security.ui.model.SecurityFilterForm;
import org.remus.giteabot.security.ui.model.SecurityViews;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The Security page over scans stored through the production import service (H2): three
 * repositories, six head branches with three scanned commits each, one commit scanned twice, one
 * merged pull request, 60 vulnerabilities in more than 500 findings, and AI verdicts. Every figure
 * is checked against a value calculated here from the generator.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class SecurityPageIntegrationTest {

    private static final long INTEGRATION = 61L;
    private static final int REPOS = 3;
    private static final int BRANCHES_PER_REPO = 2;
    private static final int COMMITS = 3;
    private static final int VULNERABILITIES = 60;
    private static final VulnerabilitySeverity[] SEVERITIES = {VulnerabilitySeverity.CRITICAL,
            VulnerabilitySeverity.HIGH, VulnerabilitySeverity.MEDIUM, VulnerabilitySeverity.LOW};

    @Autowired private MockMvc mockMvc;
    @Autowired private SecurityPageService pageService;
    @Autowired private SecurityScanImportService importService;
    @Autowired private SecurityScanRepository scanRepository;
    @Autowired private VulnerabilityOccurrenceRepository occurrenceRepository;
    @Autowired private CveImpactEntryRepository entryRepository;
    @Autowired private WorkflowOutputRepository outputRepository;
    @Autowired private PrOutcomeRepository outcomeRepository;
    @Autowired private EntityManagerFactory entityManagerFactory;

    private long bot;
    private String owner;
    private String prefix;
    private PreparedStatementCounter statements;
    /** Findings (vulnerability indexes) of the latest scan of each branch, by "repo/branch". */
    private final Map<String, List<Integer>> latest = new HashMap<>();
    private final Map<String, List<Integer>> previous = new HashMap<>();
    private Instant clock;
    private long runIds;

    @BeforeEach
    void setUp() {
        statements = new PreparedStatementCounter(entityManagerFactory);
        bot = 7_000_000L + ThreadLocalRandom.current().nextInt(1_000_000);
        owner = "sec-" + UUID.randomUUID().toString().substring(0, 8);
        prefix = "CVE-2099-" + ThreadLocalRandom.current().nextInt(10_000_000) + "-";
        clock = Instant.now().minus(2, ChronoUnit.DAYS);
        runIds = 8_000_000_000L + ThreadLocalRandom.current().nextInt(1_000_000_000);
    }

    // ------------------------------------------------------------------ fixture

    private static String repo(int r) {
        return "repo" + r;
    }

    private static String branch(int r, int b) {
        return "feature/" + (char) ('a' + b) + "-" + r;
    }

    private static long pr(int r, int b) {
        return 100L + 10L * r + b;
    }

    private static boolean npm(int r) {
        return r == 2;
    }

    /** The vulnerability indexes a scan of commit {@code c} of branch (r, b) reports. */
    private static List<Integer> findingsOf(int r, int b, int c, boolean rescan) {
        int start = (r * 7 + b * 5) % 30;
        int count = 28 + c * 2 + (rescan ? 5 : 0);
        List<Integer> out = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            out.add((start + i) % VULNERABILITIES);
        }
        return out;
    }

    private static VulnerabilitySeverity severity(int n) {
        return SEVERITIES[n % 4];
    }

    private String cve(int n) {
        return prefix + n;
    }

    /** Stores everything; returns the scan of the latest commit of branch (0, 0), which has verdicts. */
    private SecurityScan fixture() {
        SecurityScan withVerdicts = null;
        for (int r = 0; r < REPOS; r++) {
            for (int b = 0; b < BRANCHES_PER_REPO; b++) {
                for (int c = 0; c < COMMITS; c++) {
                    List<Integer> findings = findingsOf(r, b, c, false);
                    SecurityScan scan = scan(r, b, c, findings);
                    if (r == 0 && b == 0 && c == COMMITS - 1) {
                        findings = findingsOf(r, b, c, true);
                        scan = scan(r, b, c, findings); // the same commit scanned again: the latest wins
                        withVerdicts = scan;
                    }
                    if (c == COMMITS - 2) {
                        previous.put(repo(r) + "/" + branch(r, b), findings);
                    }
                    latest.put(repo(r) + "/" + branch(r, b), findings);
                }
            }
        }
        // The pull request of branch (2, 1) is merged: it only counts with "closed too".
        PrOutcome merged = new PrOutcome();
        merged.setGitIntegrationId(INTEGRATION);
        merged.setBotId(bot);
        merged.setRepoOwner(owner.toLowerCase(Locale.ROOT));
        merged.setRepoName(repo(2));
        merged.setPrNumber(pr(2, 1));
        merged.setState(PrOutcome.State.MERGED);
        merged.setClosedAt(Instant.now());
        merged.setUpdatedAt(Instant.now());
        outcomeRepository.save(merged);
        return withVerdicts;
    }

    private SecurityScan scan(int r, int b, int c, List<Integer> findings) {
        String sha = String.format("%07x", 0xa000000 + r * 100 + b * 10 + c) + "0".repeat(33);
        List<ScanFinding> report = new ArrayList<>();
        for (int n : findings) {
            report.add(finding(n, r));
        }
        long run = ++runIds;
        var result = importService.importReport(new ScanImportRequest(INTEGRATION, bot, owner, repo(r), null,
                pr(r, b), run, branch(r, b), sha, "digest-" + run), new ParsedScanReport(ReportFormat.SARIF,
                "Trivy", "0.77.0", sha, null, report, 0, false));
        SecurityScan scan = scanRepository.findById(result.scanId()).orElseThrow();
        clock = clock.plus(10, ChronoUnit.MINUTES);
        scan.setReceivedAt(clock);
        return scanRepository.save(scan);
    }

    private ScanFinding finding(int n, int r) {
        boolean npm = npm(r);
        String version = "1." + n;
        return new ScanFinding(cve(n), Set.of("GHSA-" + prefix + n), "title " + n, severity(n),
                new BigDecimal("7.5"), null, null, List.of("https://example.org/" + n), npm ? "npm" : "maven",
                npm ? null : "org.acme", "lib-" + n, npm ? "pkg:npm/lib-" + n + "@" + version
                : "pkg:maven/org.acme/lib-" + n + "@" + version, version, List.of("2." + n),
                npm ? "web/package-lock.json" : "pom.xml", null, null, null);
    }

    private void verdicts(SecurityScan scan) {
        WorkflowOutput output = output(0, 0);
        scan.setWorkflowOutputId(output.getId());
        scanRepository.save(scan);
        List<VulnerabilityOccurrence> occurrences = occurrenceRepository.findByScanIdOrderByIdAsc(scan.getId());
        int ordinal = 1;
        for (int i = 0; i < 11; i++) {
            ImpactClassification classification = switch (i) {
                case 0 -> ImpactClassification.AFFECTED_BY_CHANGE;
                case 1 -> ImpactClassification.MITIGATED_BY_CHANGE;
                case 2 -> ImpactClassification.NEEDS_HUMAN;
                case 10 -> ImpactClassification.NOT_ANALYSED;
                default -> ImpactClassification.NOT_AFFECTED;
            };
            entry(output, ordinal++, occurrences.get(i), classification,
                    i == 0 ? "[{\"path\":\"src/main/java/App.java\",\"line\":12,\"side\":\"HEAD\"}]" : null);
        }
        // A verdict on the merged pull request: only counted with "closed too".
        WorkflowOutput mergedOutput = output(2, 1);
        SecurityScan mergedScan = scanRepository.findAll().stream()
                .filter(s -> s.getBotId() == bot && branch(2, 1).equals(s.getBranch()))
                .max((a, c) -> a.getReceivedAt().compareTo(c.getReceivedAt())).orElseThrow();
        mergedScan.setWorkflowOutputId(mergedOutput.getId());
        scanRepository.save(mergedScan);
        entry(mergedOutput, 1, occurrenceRepository.findByScanIdOrderByIdAsc(mergedScan.getId()).getFirst(),
                ImpactClassification.AFFECTED_BY_CHANGE, null);
    }

    private WorkflowOutput output(int r, int b) {
        WorkflowOutput output = new WorkflowOutput();
        output.setReference("OS" + Long.toString(++runIds, 36).toUpperCase(Locale.ROOT));
        output.setGitIntegrationId(INTEGRATION);
        output.setBotId(bot);
        output.setRepoOwner(owner);
        output.setRepoName(repo(r));
        output.setPrNumber(pr(r, b));
        output.setWorkflowKey("cve-impact");
        output.setStage("FINAL");
        output.setInvocationId(UUID.randomUUID().toString());
        output.setCreatedAt(Instant.now());
        return outputRepository.save(output);
    }

    private void entry(WorkflowOutput output, int ordinal, VulnerabilityOccurrence occurrence,
                       ImpactClassification classification, String evidence) {
        CveImpactEntry entry = new CveImpactEntry();
        entry.setWorkflowOutputId(output.getId());
        entry.setOrdinal(ordinal);
        entry.setVulnerabilityId(occurrence.getVulnerabilityId());
        entry.setOccurrenceId(occurrence.getId());
        entry.setClassification(classification);
        entry.setDecidedBy(ImpactDecider.AI);
        entry.setReasoning("Reasoning " + ordinal + " for " + classification);
        entry.setEvidenceJson(evidence);
        entry.setCreatedAt(Instant.now());
        entryRepository.save(entry);
    }

    private SecurityFilterForm filter() {
        SecurityFilterForm filter = new SecurityFilterForm();
        filter.setBot(bot);
        filter.setSize(100);
        return filter;
    }

    private static int[] bySeverity(List<Integer> findings) {
        int[] counts = new int[4];
        findings.forEach(n -> counts[n % 4]++);
        return counts;
    }

    private List<String> openBranches() {
        List<String> keys = new ArrayList<>(latest.keySet());
        keys.remove(repo(2) + "/" + branch(2, 1));
        return keys;
    }

    // ------------------------------------------------------------------ tests

    @Test
    void figuresAreThoseOfEachBranchsLatestScannedCommitAndOnlyOpenPullRequestsCountByDefault() {
        verdicts(fixture());
        assertThat(occurrenceRepository.count()).isGreaterThanOrEqualTo(500);

        SecurityViews.OverviewView overview = pageService.overview(filter(), Locale.ENGLISH);
        int[] expected = new int[4];
        Set<Integer> distinct = new HashSet<>();
        for (String key : openBranches()) {
            int[] counts = bySeverity(latest.get(key));
            for (int i = 0; i < 4; i++) {
                expected[i] += counts[i];
            }
            distinct.addAll(latest.get(key));
        }
        assertThat(overview.latest().critical()).isEqualTo(expected[0]);
        assertThat(overview.latest().high()).isEqualTo(expected[1]);
        assertThat(overview.latest().medium()).isEqualTo(expected[2]);
        assertThat(overview.latest().low()).isEqualTo(expected[3]);
        assertThat(overview.latest().total()).isEqualTo(expected[0] + expected[1] + expected[2] + expected[3]);
        assertThat(overview.distinctVulnerabilities()).isEqualTo(distinct.size());
        assertThat(overview.branches()).isEqualTo(5);
        assertThat(overview.repositories()).isEqualTo(3);
        assertThat(overview.commits()).isEqualTo(15);
        assertThat(overview.scans()).isEqualTo(16);
        assertThat(overview.affected()).isEqualTo(1);
        assertThat(overview.mitigated()).isEqualTo(1);
        assertThat(overview.needsReview()).isEqualTo(1);
        assertThat(overview.notAffected()).isEqualTo(7);
        assertThat(overview.notAnalysed()).isEqualTo(1);
        assertThat(overview.top()).hasSizeLessThanOrEqualTo(5).allSatisfy(t ->
                assertThat(t.severity()).isIn(VulnerabilitySeverity.CRITICAL, VulnerabilitySeverity.HIGH));
        assertThat(overview.top().getFirst().severity()).isEqualTo(VulnerabilitySeverity.CRITICAL);

        SecurityViews.BranchesView branches = pageService.branches(filter(), Locale.ENGLISH);
        assertThat(branches.rows().total()).isEqualTo(5);
        for (SecurityViews.BranchRow row : branches.rows().rows()) {
            String key = row.project().substring(row.project().indexOf('/') + 1) + "/" + row.branch();
            assertThat(row.figures().total()).as(key).isEqualTo(latest.get(key).size());
            assertThat(row.delta()).as(key).isEqualTo(latest.get(key).size() - previous.get(key).size());
            assertThat(row.commits()).isEqualTo(COMMITS);
            assertThat(row.pr().state().name()).isEqualTo("OPEN");
            assertThat(row.commitMatches()).isTrue();
        }
        assertThat(branches.rows().rows().stream().filter(row -> row.branch().equals(branch(0, 0))).findFirst()
                .orElseThrow().delta()).isEqualTo(7);

        SecurityViews.CommitsView commits = pageService.commits(filter(), Locale.ENGLISH);
        assertThat(commits.rows().total()).isEqualTo(16);
        assertThat(commits.rows().rows()).filteredOn(row -> row.superseded()).hasSize(1);
        SecurityViews.CommitRow withVerdicts = commits.rows().rows().stream()
                .filter(row -> row.outputReference() != null).findFirst().orElseThrow();
        assertThat(withVerdicts.affected()).isEqualTo(1);
        assertThat(withVerdicts.mitigated()).isEqualTo(1);
        assertThat(withVerdicts.needsReview()).isEqualTo(1);
        assertThat(withVerdicts.superseded()).isFalse();

        Set<String> locations = new LinkedHashSet<>();
        for (String key : openBranches()) {
            int r = key.charAt(4) - '0';
            latest.get(key).forEach(n -> locations.add(n + (npm(r) ? "/npm" : "/maven")));
        }
        SecurityViews.VulnerabilitiesView vulnerabilities = pageService.vulnerabilities(filter(), Locale.ENGLISH);
        assertThat(vulnerabilities.rows().total()).isEqualTo(locations.size());
        assertThat(vulnerabilities.rows().rows().getFirst().severity()).isEqualTo(VulnerabilitySeverity.CRITICAL);
    }

    @Test
    void closedPullRequestsAndFindingFiltersChangeTheFigures() {
        verdicts(fixture());
        SecurityFilterForm all = filter();
        all.setState("all");
        SecurityViews.OverviewView overview = pageService.overview(all, Locale.ENGLISH);
        assertThat(overview.branches()).isEqualTo(6);
        assertThat(overview.commits()).isEqualTo(18);
        assertThat(overview.affected()).isEqualTo(2);
        assertThat(overview.latest().total()).isEqualTo(latest.values().stream().mapToInt(List::size).sum());

        SecurityFilterForm high = filter();
        high.setSeverity("high");
        SecurityViews.OverviewView highOnly = pageService.overview(high, Locale.ENGLISH);
        int expected = openBranches().stream().map(latest::get).mapToInt(f -> bySeverity(f)[0] + bySeverity(f)[1])
                .sum();
        assertThat(highOnly.latest().total()).isEqualTo(expected);
        assertThat(highOnly.latest().medium()).isZero();
        assertThat(highOnly.latest().low()).isZero();

        SecurityFilterForm npmOnly = filter();
        npmOnly.setEcosystem("NPM");
        assertThat(pageService.overview(npmOnly, Locale.ENGLISH).latest().total())
                .isEqualTo(latest.get(repo(2) + "/" + branch(2, 0)).size());

        SecurityFilterForm search = filter();
        search.setQ(cve(5));
        SecurityViews.VulnerabilitiesView found = pageService.vulnerabilities(search, Locale.ENGLISH);
        assertThat(found.rows().rows()).isNotEmpty().allSatisfy(row -> assertThat(row.primaryId()).isEqualTo(cve(5)));
        SecurityFilterForm alias = filter();
        alias.setQ("ghsa-" + prefix.toLowerCase(Locale.ROOT) + "5");
        assertThat(pageService.vulnerabilities(alias, Locale.ENGLISH).rows().rows())
                .extracting(SecurityViews.VulnerabilityRow::primaryId).contains(cve(5));

        SecurityFilterForm oneBranch = filter();
        oneBranch.setBranch(branch(0, 0));
        SecurityViews.OverviewView single = pageService.overview(oneBranch, Locale.ENGLISH);
        assertThat(single.singleBranch()).isTrue();
        assertThat(single.branches()).isEqualTo(1);
        assertThat(single.commits()).isEqualTo(COMMITS);
    }

    @Test
    void theDetailShowsWhereAVulnerabilityIsAndItsVerdicts() {
        SecurityScan scan = fixture();
        verdicts(scan);
        String affectedId = cve(findingsOf(0, 0, 2, true).getFirst());
        SecurityViews.DetailView detail = pageService.detail(affectedId, filter(), Locale.ENGLISH);
        assertThat(detail.found()).isTrue();
        assertThat(detail.severity()).isNotNull();
        assertThat(detail.aliases()).hasSize(1);
        assertThat(detail.verdicts()).singleElement().satisfies(v -> {
            assertThat(v.classification()).isEqualTo(ImpactClassification.AFFECTED_BY_CHANGE);
            assertThat(v.evidence()).singleElement().satisfies(l -> assertThat(l.path()).isEqualTo("src/main/java/App.java:12"));
        });
        int expectedBranches = (int) openBranches().stream().filter(key -> latest.get(key)
                .contains(findingsOf(0, 0, 2, true).getFirst())).count();
        assertThat(detail.presence()).hasSize(expectedBranches);
        assertThat(pageService.detail("CVE-0000-unknown", filter(), Locale.ENGLISH).found()).isFalse();
    }

    @Test
    void everyTabRendersEmptyAndWithData() throws Exception {
        String empty = "nobody-" + UUID.randomUUID() + "/none";
        for (String tab : List.of("", "/branches", "/commits", "/vulnerabilities", "/vulnerabilities/CVE-0000-1")) {
            mockMvc.perform(get("/security" + tab).param("project", empty).with(user("admin")))
                    .andExpect(status().isOk()).andExpect(content().string(containsString("securityPage")));
        }
        SecurityScan scan = fixture();
        verdicts(scan);
        String botParam = Long.toString(bot);
        mockMvc.perform(get("/security").param("bot", botParam).with(user("admin")))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("branchChart")))
                .andExpect(content().string(containsString(cve(0).substring(0, 9))));
        mockMvc.perform(get("/security/branches").param("bot", botParam).with(user("admin")))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString(branch(0, 0))))
                .andExpect(content().string(not(containsString(branch(2, 1)))));
        mockMvc.perform(get("/security/branches").param("bot", botParam).param("state", "all").with(user("admin")))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString(branch(2, 1))))
                .andExpect(content().string(containsString("merged")));
        mockMvc.perform(get("/security/commits").param("bot", botParam).with(user("admin")))
                .andExpect(status().isOk()).andExpect(content().string(containsString("rescanned")));
        mockMvc.perform(get("/security/vulnerabilities").param("bot", botParam).param("q", cve(4))
                        .with(user("admin")))
                .andExpect(status().isOk()).andExpect(content().string(containsString(cve(4))));
        mockMvc.perform(get("/security/vulnerabilities/" + cve(findingsOf(0, 0, 2, true).getFirst()))
                        .param("bot", botParam).with(user("admin")))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Affected by the change")))
                .andExpect(content().string(containsString("Reasoning 1 for AFFECTED_BY_CHANGE")));
        mockMvc.perform(get("/security").param("bot", botParam).param("branch", branch(0, 0)).with(user("admin")))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("4 scans · 1 branch · 1 repository")));
        mockMvc.perform(get("/security").param("bot", botParam).with(user("admin")).locale(Locale.GERMAN))
                .andExpect(status().isOk()).andExpect(content().string(containsString("Sicherheit")));
    }

    @Test
    void aPageTakesTheSameNumberOfQueriesHoweverManyScansThereAre() {
        SecurityFilterForm none = filter();
        none.setBot(bot + 1);
        long overview = statements.count(() -> pageService.overview(none, Locale.ENGLISH));
        long branches = statements.count(() -> pageService.branches(none, Locale.ENGLISH));
        long vulnerabilities = statements.count(() -> pageService.vulnerabilities(none, Locale.ENGLISH));

        verdicts(fixture());

        // One more read at most: the latest commits' findings and the bots for the links are skipped without rows.
        assertThat(statements.count(() -> pageService.overview(filter(), Locale.ENGLISH)))
                .isLessThanOrEqualTo(overview + 1);
        assertThat(statements.count(() -> pageService.branches(filter(), Locale.ENGLISH)))
                .isLessThanOrEqualTo(branches + 1);
        assertThat(statements.count(() -> pageService.vulnerabilities(filter(), Locale.ENGLISH)))
                .isLessThanOrEqualTo(vulnerabilities + 2);
    }
}
