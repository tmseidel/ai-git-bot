package org.remus.giteabot.security.ui;

import jakarta.persistence.EntityManager;
import jakarta.persistence.TypedQuery;
import lombok.RequiredArgsConstructor;
import org.remus.giteabot.admin.BotRepository;
import org.remus.giteabot.admin.entity.Bot;
import org.remus.giteabot.reviewquality.entity.PrOutcome;
import org.remus.giteabot.security.entity.Vulnerability;
import org.remus.giteabot.security.model.ImpactClassification;
import org.remus.giteabot.security.model.ImpactDecider;
import org.remus.giteabot.security.model.ScanStatus;
import org.remus.giteabot.security.model.VulnerabilitySeverity;
import org.remus.giteabot.security.ui.model.SecurityFacts.Dataset;
import org.remus.giteabot.security.ui.model.SecurityFacts.OccurrenceFact;
import org.remus.giteabot.security.ui.model.SecurityFacts.PrKey;
import org.remus.giteabot.security.ui.model.SecurityFacts.PrState;
import org.remus.giteabot.security.ui.model.SecurityFacts.ScanFact;
import org.remus.giteabot.security.ui.model.SecurityFacts.SeverityCounts;
import org.remus.giteabot.security.ui.model.SecurityFacts.VerdictFact;
import org.remus.giteabot.security.ui.model.SecurityFilterForm;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Reads the facts of the Security page. Every read is one query over the selected scope and period
 * (the latest commits' findings one query per {@value #ID_CHUNK} scans), so a page takes a fixed
 * number of queries however many scans and findings there are.
 */
@Service
@RequiredArgsConstructor
public class SecurityPageLoader {

    /** Scan ids per {@code IN} list. */
    static final int ID_CHUNK = 500;

    private final EntityManager entityManager;
    private final BotRepository botRepository;

    /** The scans of the period with their figures, the pull requests' states and the verdicts. */
    @Transactional(readOnly = true)
    public Dataset load(SecurityFilterForm filter, SecurityFilterForm.Window window) {
        return new Dataset(scans(filter, window), counts(filter, window), prStates(filter), verdicts(filter, window,
                null));
    }

    /** The findings of the given scans that pass the finding filters (severity, ecosystem, search). */
    @Transactional(readOnly = true)
    public List<OccurrenceFact> occurrences(SecurityFilterForm filter, Collection<Long> scanIds) {
        List<Long> ids = new ArrayList<>(scanIds);
        List<OccurrenceFact> facts = new ArrayList<>();
        for (int start = 0; start < ids.size(); start += ID_CHUNK) {
            Where where = new Where("oc.scanId IN :ids").param("ids", ids.subList(start,
                    Math.min(ids.size(), start + ID_CHUNK)));
            findings(where, filter);
            facts.addAll(occurrences(where));
        }
        return facts;
    }

    /** One vulnerability by its primary ID. */
    @Transactional(readOnly = true)
    public Optional<Vulnerability> vulnerability(String primaryId) {
        return entityManager.createQuery("SELECT v FROM Vulnerability v WHERE v.primaryId = :id", Vulnerability.class)
                .setParameter("id", primaryId).getResultStream().findFirst();
    }

    /** Every finding of one vulnerability in the scans of the scope and period. */
    @Transactional(readOnly = true)
    public List<OccurrenceFact> occurrencesOf(long vulnerabilityId, SecurityFilterForm filter,
                                              SecurityFilterForm.Window window) {
        Where where = new Where("oc.vulnerabilityId = :vulnerability AND s.id = oc.scanId")
                .param("vulnerability", vulnerabilityId);
        scans(where, filter, window);
        return occurrences(where, ", SecurityScan s");
    }

    /** The verdicts of the period on one vulnerability. */
    @Transactional(readOnly = true)
    public List<VerdictFact> verdictsOf(long vulnerabilityId, SecurityFilterForm filter,
                                        SecurityFilterForm.Window window) {
        return verdicts(filter, window, vulnerabilityId);
    }

    /** Bot names by id, for the filter. */
    @Transactional(readOnly = true)
    public Map<Long, String> botOptions() {
        Map<Long, String> names = new LinkedHashMap<>();
        for (Bot bot : botRepository.findAll()) {
            names.put(bot.getId(), bot.getName());
        }
        return names;
    }

    /** {@code owner/repo} of every scanned repository, for the filter. */
    @Transactional(readOnly = true)
    public List<String> projectOptions() {
        return entityManager.createQuery("SELECT DISTINCT s.repoOwner, s.repoName FROM SecurityScan s", Object[].class)
                .getResultList().stream().map(row -> row[0] + "/" + row[1]).distinct()
                .sorted(String.CASE_INSENSITIVE_ORDER).toList();
    }

    /** The ecosystems findings were reported for, for the filter. */
    @Transactional(readOnly = true)
    public List<String> ecosystemOptions() {
        return entityManager.createQuery("SELECT DISTINCT LOWER(oc.ecosystem) FROM VulnerabilityOccurrence oc "
                        + "WHERE oc.ecosystem IS NOT NULL", String.class).getResultList().stream()
                .filter(value -> value != null && !value.isBlank()).sorted().toList();
    }

    // ------------------------------------------------------------------ reads

    private List<ScanFact> scans(SecurityFilterForm filter, SecurityFilterForm.Window window) {
        Where where = new Where("1 = 1");
        scans(where, filter, window);
        List<ScanFact> scans = new ArrayList<>();
        for (Object[] row : where.bind(entityManager.createQuery("SELECT s.id, s.gitIntegrationId, s.botId, "
                + "s.repoOwner, s.repoName, s.prNumber, s.workflowOutputId, o.reference, s.branch, s.commitSha, "
                + "s.commitMatches, s.toolName, s.toolVersion, s.status, s.receivedAt FROM SecurityScan s "
                + "LEFT JOIN WorkflowOutput o ON o.id = s.workflowOutputId WHERE " + where
                + " ORDER BY s.receivedAt, s.id", Object[].class)).getResultList()) {
            scans.add(new ScanFact((Long) row[0], (Long) row[1], (Long) row[2], (String) row[3], (String) row[4],
                    (Long) row[5], (Long) row[6], (String) row[7], (String) row[8], (String) row[9],
                    (Boolean) row[10], (String) row[11], (String) row[12], (ScanStatus) row[13], (Instant) row[14]));
        }
        return scans;
    }

    private Map<Long, SeverityCounts> counts(SecurityFilterForm filter, SecurityFilterForm.Window window) {
        Where where = new Where("s.id = oc.scanId AND v.id = oc.vulnerabilityId");
        scans(where, filter, window);
        findings(where, filter);
        Map<Long, SeverityCounts> counts = new HashMap<>();
        for (Object[] row : where.bind(entityManager.createQuery("SELECT oc.scanId, oc.severityReported, COUNT(oc) "
                + "FROM VulnerabilityOccurrence oc, SecurityScan s, Vulnerability v WHERE " + where
                + " GROUP BY oc.scanId, oc.severityReported", Object[].class)).getResultList()) {
            counts.merge((Long) row[0], SeverityCounts.NONE.plus((VulnerabilitySeverity) row[1],
                    ((Number) row[2]).intValue()), SecurityPageLoader::sum);
        }
        return counts;
    }

    /** Merged and closed pull requests; one without a row, or reopened, is open. */
    private Map<PrKey, PrState> prStates(SecurityFilterForm filter) {
        Where where = new Where("p.state <> :open").param("open", PrOutcome.State.OPEN);
        if (filter.owner() != null && filter.repo() != null) {
            where.and("p.repoOwner = :owner AND p.repoName = :repo").param("owner", filter.owner())
                    .param("repo", filter.repo());
        }
        Map<PrKey, PrState> states = new HashMap<>();
        for (Object[] row : where.bind(entityManager.createQuery("SELECT p.gitIntegrationId, p.repoOwner, "
                + "p.repoName, p.prNumber, p.state FROM PrOutcome p WHERE " + where + " ORDER BY p.updatedAt",
                Object[].class)).getResultList()) {
            // Several bots may have recorded the same pull request; the latest record wins.
            states.put(PrKey.of((Long) row[0], (String) row[1], (String) row[2], (Long) row[3]),
                    row[4] == PrOutcome.State.MERGED ? PrState.MERGED : PrState.CLOSED);
        }
        return states;
    }

    private List<VerdictFact> verdicts(SecurityFilterForm filter, SecurityFilterForm.Window window,
                                       Long vulnerabilityId) {
        Where where = new Where("e.createdAt >= :from AND e.createdAt < :to")
                .param("from", window.from()).param("to", window.to());
        if (vulnerabilityId != null) {
            where.and("e.vulnerabilityId = :vulnerability").param("vulnerability", vulnerabilityId);
        }
        scope(where, filter, "o.botId", "o.repoOwner", "o.repoName");
        if (filter.effectiveBranch() != null) {
            where.and("s.branch = :branch").param("branch", filter.effectiveBranch());
        }
        VulnerabilitySeverity min = filter.minSeverity();
        if (min != null) {
            where.and("((oc.id IS NOT NULL AND oc.severityReported IN :severities) "
                    + "OR (oc.id IS NULL AND v.severity IN :severities))").param("severities", atLeast(min));
        }
        if (filter.effectiveEcosystem() != null) {
            where.and("LOWER(oc.ecosystem) = :ecosystem").param("ecosystem", filter.effectiveEcosystem());
        }
        if (filter.effectiveQuery() != null) {
            where.and(SEARCH).param("q", like(filter.effectiveQuery()));
        }
        List<VerdictFact> verdicts = new ArrayList<>();
        for (Object[] row : where.bind(entityManager.createQuery("SELECT e.id, o.id, o.reference, e.ordinal, "
                + "e.vulnerabilityId, v.primaryId, e.classification, e.decidedBy, e.reasoning, e.evidenceJson, "
                + "e.createdAt, o.gitIntegrationId, o.botId, o.repoOwner, o.repoName, o.prNumber, s.branch, "
                + "s.commitSha FROM CveImpactEntry e JOIN WorkflowOutput o ON o.id = e.workflowOutputId "
                + "JOIN Vulnerability v ON v.id = e.vulnerabilityId "
                + "LEFT JOIN SecurityScan s ON s.workflowOutputId = o.id "
                + "LEFT JOIN VulnerabilityOccurrence oc ON oc.id = e.occurrenceId WHERE " + where
                + " ORDER BY e.createdAt DESC, e.id DESC", Object[].class)).getResultList()) {
            verdicts.add(new VerdictFact((Long) row[0], (Long) row[1], (String) row[2], ((Number) row[3]).intValue(),
                    (Long) row[4], (String) row[5], (ImpactClassification) row[6], (ImpactDecider) row[7],
                    (String) row[8], (String) row[9], (Instant) row[10], (Long) row[11], (Long) row[12],
                    (String) row[13], (String) row[14], (Long) row[15], (String) row[16], (String) row[17]));
        }
        return verdicts;
    }

    private List<OccurrenceFact> occurrences(Where where) {
        return occurrences(where, "");
    }

    private List<OccurrenceFact> occurrences(Where where, String extraFrom) {
        List<OccurrenceFact> facts = new ArrayList<>();
        for (Object[] row : where.bind(entityManager.createQuery("SELECT oc.scanId, oc.vulnerabilityId, "
                + "v.primaryId, v.aliasesJson, oc.severityReported, oc.ecosystem, oc.packageNamespace, "
                + "oc.packageName, oc.installedVersion, oc.fixedVersionsJson, oc.manifestPath "
                + "FROM VulnerabilityOccurrence oc JOIN Vulnerability v ON v.id = oc.vulnerabilityId" + extraFrom
                + " WHERE " + where + " ORDER BY oc.id", Object[].class)).getResultList()) {
            facts.add(new OccurrenceFact((Long) row[0], (Long) row[1], (String) row[2], (String) row[3],
                    (VulnerabilitySeverity) row[4], (String) row[5], (String) row[6], (String) row[7],
                    (String) row[8], (String) row[9], (String) row[10]));
        }
        return facts;
    }

    // ------------------------------------------------------------------ conditions

    /** Matches the vulnerability ID, an alias or the package; {@code !} escapes the wildcards. */
    private static final String SEARCH = "(LOWER(v.primaryId) LIKE :q ESCAPE '!' OR LOWER(v.aliasesJson) LIKE :q "
            + "ESCAPE '!' OR LOWER(oc.packageName) LIKE :q ESCAPE '!' OR LOWER(oc.packageNamespace) LIKE :q "
            + "ESCAPE '!')";

    private static void scans(Where where, SecurityFilterForm filter, SecurityFilterForm.Window window) {
        where.and("s.receivedAt >= :from AND s.receivedAt < :to").param("from", window.from())
                .param("to", window.to());
        scope(where, filter, "s.botId", "s.repoOwner", "s.repoName");
        if (filter.effectiveBranch() != null) {
            where.and("s.branch = :branch").param("branch", filter.effectiveBranch());
        }
    }

    private static void findings(Where where, SecurityFilterForm filter) {
        VulnerabilitySeverity min = filter.minSeverity();
        if (min != null) {
            where.and("oc.severityReported IN :severities").param("severities", atLeast(min));
        }
        if (filter.effectiveEcosystem() != null) {
            where.and("LOWER(oc.ecosystem) = :ecosystem").param("ecosystem", filter.effectiveEcosystem());
        }
        if (filter.effectiveQuery() != null) {
            where.and(SEARCH).param("q", like(filter.effectiveQuery()));
        }
    }

    private static void scope(Where where, SecurityFilterForm filter, String bot, String owner, String repo) {
        if (filter.getBot() != null) {
            where.and(bot + " = :bot").param("bot", filter.getBot());
        }
        if (filter.owner() != null && filter.repo() != null) {
            where.and("LOWER(" + owner + ") = :owner AND LOWER(" + repo + ") = :repo")
                    .param("owner", filter.owner()).param("repo", filter.repo());
        }
    }

    static List<VulnerabilitySeverity> atLeast(VulnerabilitySeverity min) {
        return Arrays.stream(VulnerabilitySeverity.values())
                .filter(severity -> severity != VulnerabilitySeverity.UNKNOWN && severity.isAtLeast(min)).toList();
    }

    /** {@code %text%} with {@code !}, {@code %} and {@code _} escaped by {@code !}. */
    static String like(String text) {
        return "%" + text.toLowerCase(Locale.ROOT).replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%";
    }

    private static SeverityCounts sum(SeverityCounts a, SeverityCounts b) {
        return new SeverityCounts(a.critical() + b.critical(), a.high() + b.high(), a.medium() + b.medium(),
                a.low() + b.low(), a.unknown() + b.unknown());
    }

    /** A JPQL condition with its parameters. */
    private static final class Where {

        private final StringBuilder condition;
        private final Map<String, Object> params = new LinkedHashMap<>();

        Where(String first) {
            this.condition = new StringBuilder(first);
        }

        Where and(String next) {
            condition.append(" AND ").append(next);
            return this;
        }

        Where param(String name, Object value) {
            params.put(name, value);
            return this;
        }

        <T> TypedQuery<T> bind(TypedQuery<T> query) {
            params.forEach(query::setParameter);
            return query;
        }

        @Override
        public String toString() {
            return condition.toString();
        }
    }
}
