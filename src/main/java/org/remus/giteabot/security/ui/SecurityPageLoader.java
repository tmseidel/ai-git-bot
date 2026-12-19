package org.remus.giteabot.security.ui;

import jakarta.persistence.EntityManager;
import jakarta.persistence.Tuple;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.Join;
import jakarta.persistence.criteria.JoinType;
import jakarta.persistence.criteria.Path;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import lombok.RequiredArgsConstructor;
import org.remus.giteabot.admin.BotRepository;
import org.remus.giteabot.admin.entity.Bot;
import org.remus.giteabot.review.structured.entity.WorkflowOutput;
import org.remus.giteabot.review.structured.entity.WorkflowOutput_;
import org.remus.giteabot.reviewquality.entity.PrOutcome;
import org.remus.giteabot.reviewquality.entity.PrOutcome_;
import org.remus.giteabot.security.entity.CveImpactEntry;
import org.remus.giteabot.security.entity.CveImpactEntry_;
import org.remus.giteabot.security.entity.SecurityScan;
import org.remus.giteabot.security.entity.SecurityScan_;
import org.remus.giteabot.security.entity.Vulnerability;
import org.remus.giteabot.security.entity.VulnerabilityOccurrence;
import org.remus.giteabot.security.entity.VulnerabilityOccurrence_;
import org.remus.giteabot.security.entity.Vulnerability_;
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
        CriteriaBuilder cb = entityManager.getCriteriaBuilder();
        List<OccurrenceFact> facts = new ArrayList<>();
        for (int start = 0; start < ids.size(); start += ID_CHUNK) {
            CriteriaQuery<OccurrenceFact> query = cb.createQuery(OccurrenceFact.class);
            Root<VulnerabilityOccurrence> occurrence = query.from(VulnerabilityOccurrence.class);
            Root<Vulnerability> vulnerability = query.from(Vulnerability.class);
            List<Predicate> predicates = findings(cb, occurrence, vulnerability, filter);
            predicates.add(occurrence.get(VulnerabilityOccurrence_.scanId).in(
                    ids.subList(start, Math.min(ids.size(), start + ID_CHUNK))));
            facts.addAll(occurrences(cb, query, occurrence, vulnerability, predicates));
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
        CriteriaBuilder cb = entityManager.getCriteriaBuilder();
        CriteriaQuery<OccurrenceFact> query = cb.createQuery(OccurrenceFact.class);
        Root<VulnerabilityOccurrence> occurrence = query.from(VulnerabilityOccurrence.class);
        Root<SecurityScan> scan = query.from(SecurityScan.class);
        Root<Vulnerability> vulnerability = query.from(Vulnerability.class);
        List<Predicate> predicates = scans(cb, scan, filter, window);
        predicates.add(cb.equal(scan.get(SecurityScan_.id), occurrence.get(VulnerabilityOccurrence_.scanId)));
        predicates.add(cb.equal(occurrence.get(VulnerabilityOccurrence_.vulnerabilityId), vulnerabilityId));
        return occurrences(cb, query, occurrence, vulnerability, predicates);
    }

    /** Runs {@code query} over the occurrences joined to their vulnerability that pass {@code predicates}. */
    private List<OccurrenceFact> occurrences(CriteriaBuilder cb, CriteriaQuery<OccurrenceFact> query,
                                             Root<VulnerabilityOccurrence> occurrence,
                                             Root<Vulnerability> vulnerability, List<Predicate> conditions) {
        List<Predicate> predicates = new ArrayList<>(conditions);
        predicates.add(cb.equal(vulnerability.get(Vulnerability_.id),
                occurrence.get(VulnerabilityOccurrence_.vulnerabilityId)));
        query.select(cb.construct(OccurrenceFact.class,
                        occurrence.get(VulnerabilityOccurrence_.scanId),
                        occurrence.get(VulnerabilityOccurrence_.vulnerabilityId),
                        vulnerability.get(Vulnerability_.primaryId),
                        vulnerability.get(Vulnerability_.aliasesJson),
                        occurrence.get(VulnerabilityOccurrence_.severityReported),
                        occurrence.get(VulnerabilityOccurrence_.ecosystem),
                        occurrence.get(VulnerabilityOccurrence_.packageNamespace),
                        occurrence.get(VulnerabilityOccurrence_.packageName),
                        occurrence.get(VulnerabilityOccurrence_.installedVersion),
                        occurrence.get(VulnerabilityOccurrence_.fixedVersionsJson),
                        occurrence.get(VulnerabilityOccurrence_.manifestPath)))
                .where(predicates)
                .orderBy(cb.asc(occurrence.get(VulnerabilityOccurrence_.id)));
        return entityManager.createQuery(query).getResultList();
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
        CriteriaBuilder cb = entityManager.getCriteriaBuilder();
        CriteriaQuery<ScanFact> query = cb.createQuery(ScanFact.class);
        Root<SecurityScan> scan = query.from(SecurityScan.class);
        Join<SecurityScan, WorkflowOutput> output = scan.join(WorkflowOutput.class, JoinType.LEFT);
        output.on(cb.equal(output.get(WorkflowOutput_.id), scan.get(SecurityScan_.workflowOutputId)));
        Path<Long> id = scan.get(SecurityScan_.id);
        Path<Instant> receivedAt = scan.get(SecurityScan_.receivedAt);
        query.select(cb.construct(ScanFact.class, id, scan.get(SecurityScan_.gitIntegrationId),
                        scan.get(SecurityScan_.botId), scan.get(SecurityScan_.repoOwner),
                        scan.get(SecurityScan_.repoName), scan.get(SecurityScan_.prNumber),
                        scan.get(SecurityScan_.workflowOutputId), output.get(WorkflowOutput_.reference),
                        scan.get(SecurityScan_.branch), scan.get(SecurityScan_.commitSha),
                        scan.get(SecurityScan_.commitMatches), scan.get(SecurityScan_.toolName),
                        scan.get(SecurityScan_.toolVersion), scan.get(SecurityScan_.status), receivedAt))
                .where(scans(cb, scan, filter, window))
                .orderBy(cb.asc(receivedAt), cb.asc(id));
        return entityManager.createQuery(query).getResultList();
    }

    private Map<Long, SeverityCounts> counts(SecurityFilterForm filter, SecurityFilterForm.Window window) {
        CriteriaBuilder cb = entityManager.getCriteriaBuilder();
        CriteriaQuery<Tuple> query = cb.createTupleQuery();
        Root<VulnerabilityOccurrence> occurrence = query.from(VulnerabilityOccurrence.class);
        Root<SecurityScan> scan = query.from(SecurityScan.class);
        Root<Vulnerability> vulnerability = query.from(Vulnerability.class);
        List<Predicate> predicates = new ArrayList<>();
        predicates.add(cb.equal(scan.get(SecurityScan_.id), occurrence.get(VulnerabilityOccurrence_.scanId)));
        predicates.add(cb.equal(vulnerability.get(Vulnerability_.id),
                occurrence.get(VulnerabilityOccurrence_.vulnerabilityId)));
        predicates.addAll(scans(cb, scan, filter, window));
        predicates.addAll(findings(cb, occurrence, vulnerability, filter));
        Path<Long> scanId = occurrence.get(VulnerabilityOccurrence_.scanId);
        Path<VulnerabilitySeverity> severity = occurrence.get(VulnerabilityOccurrence_.severityReported);
        Expression<Long> count = cb.count(occurrence);
        query.select(cb.tuple(scanId, severity, count)).where(predicates).groupBy(scanId, severity);
        Map<Long, SeverityCounts> counts = new HashMap<>();
        for (Tuple row : entityManager.createQuery(query).getResultList()) {
            counts.merge(row.get(scanId), SeverityCounts.NONE.plus(row.get(severity), row.get(count).intValue()),
                    SecurityPageLoader::sum);
        }
        return counts;
    }

    /** Merged and closed pull requests; one without a row, or reopened, is open. */
    private Map<PrKey, PrState> prStates(SecurityFilterForm filter) {
        CriteriaBuilder cb = entityManager.getCriteriaBuilder();
        CriteriaQuery<Tuple> query = cb.createTupleQuery();
        Root<PrOutcome> outcome = query.from(PrOutcome.class);
        List<Predicate> predicates = new ArrayList<>();
        predicates.add(cb.notEqual(outcome.get(PrOutcome_.state), PrOutcome.State.OPEN));
        // Outcomes are stored lower-cased; every bot's record of a pull request counts, so the bot is left out.
        predicates.addAll(filter.repositoryScope().lowerCasedPredicates(cb, null,
                outcome.get(PrOutcome_.repoOwner), outcome.get(PrOutcome_.repoName)));
        Path<Long> integrationId = outcome.get(PrOutcome_.gitIntegrationId);
        Path<String> repoOwner = outcome.get(PrOutcome_.repoOwner);
        Path<String> repoName = outcome.get(PrOutcome_.repoName);
        Path<Long> prNumber = outcome.get(PrOutcome_.prNumber);
        Path<PrOutcome.State> state = outcome.get(PrOutcome_.state);
        query.select(cb.tuple(integrationId, repoOwner, repoName, prNumber, state))
                .where(predicates)
                .orderBy(cb.asc(outcome.get(PrOutcome_.updatedAt)));
        Map<PrKey, PrState> states = new HashMap<>();
        for (Tuple row : entityManager.createQuery(query).getResultList()) {
            // Several bots may have recorded the same pull request; the latest record wins.
            states.put(PrKey.of(row.get(integrationId), row.get(repoOwner), row.get(repoName), row.get(prNumber)),
                    row.get(state) == PrOutcome.State.MERGED ? PrState.MERGED : PrState.CLOSED);
        }
        return states;
    }

    private List<VerdictFact> verdicts(SecurityFilterForm filter, SecurityFilterForm.Window window,
                                       Long vulnerabilityId) {
        CriteriaBuilder cb = entityManager.getCriteriaBuilder();
        CriteriaQuery<VerdictFact> query = cb.createQuery(VerdictFact.class);
        Root<CveImpactEntry> entry = query.from(CveImpactEntry.class);
        Join<CveImpactEntry, WorkflowOutput> output = entry.join(WorkflowOutput.class, JoinType.INNER);
        output.on(cb.equal(output.get(WorkflowOutput_.id), entry.get(CveImpactEntry_.workflowOutputId)));
        Join<CveImpactEntry, Vulnerability> vulnerability = entry.join(Vulnerability.class, JoinType.INNER);
        vulnerability.on(cb.equal(vulnerability.get(Vulnerability_.id),
                entry.get(CveImpactEntry_.vulnerabilityId)));
        Join<CveImpactEntry, SecurityScan> scan = entry.join(SecurityScan.class, JoinType.LEFT);
        scan.on(cb.equal(scan.get(SecurityScan_.workflowOutputId), output.get(WorkflowOutput_.id)));
        Join<CveImpactEntry, VulnerabilityOccurrence> occurrence =
                entry.join(VulnerabilityOccurrence.class, JoinType.LEFT);
        occurrence.on(cb.equal(occurrence.get(VulnerabilityOccurrence_.id),
                entry.get(CveImpactEntry_.occurrenceId)));
        List<Predicate> predicates = new ArrayList<>();
        predicates.add(cb.greaterThanOrEqualTo(entry.get(CveImpactEntry_.createdAt), window.from()));
        predicates.add(cb.lessThan(entry.get(CveImpactEntry_.createdAt), window.to()));
        if (vulnerabilityId != null) {
            predicates.add(cb.equal(entry.get(CveImpactEntry_.vulnerabilityId), vulnerabilityId));
        }
        predicates.addAll(filter.repositoryScope().predicates(cb, output.get(WorkflowOutput_.botId),
                output.get(WorkflowOutput_.repoOwner), output.get(WorkflowOutput_.repoName)));
        if (filter.effectiveBranch() != null) {
            predicates.add(cb.equal(scan.get(SecurityScan_.branch), filter.effectiveBranch()));
        }
        VulnerabilitySeverity min = filter.minSeverity();
        if (min != null) {
            Collection<VulnerabilitySeverity> severities = atLeast(min);
            predicates.add(cb.or(
                    cb.and(cb.isNotNull(occurrence.get(VulnerabilityOccurrence_.id)),
                            occurrence.get(VulnerabilityOccurrence_.severityReported).in(severities)),
                    cb.and(cb.isNull(occurrence.get(VulnerabilityOccurrence_.id)),
                            vulnerability.get(Vulnerability_.severity).in(severities))));
        }
        if (filter.effectiveEcosystem() != null) {
            predicates.add(cb.equal(cb.lower(occurrence.get(VulnerabilityOccurrence_.ecosystem)),
                    filter.effectiveEcosystem()));
        }
        if (filter.effectiveQuery() != null) {
            predicates.add(search(cb, vulnerability, occurrence, filter.effectiveQuery()));
        }
        Path<Long> entryId = entry.get(CveImpactEntry_.id);
        Path<Instant> createdAt = entry.get(CveImpactEntry_.createdAt);
        query.select(cb.construct(VerdictFact.class, entryId, output.get(WorkflowOutput_.id),
                        output.get(WorkflowOutput_.reference), entry.get(CveImpactEntry_.ordinal),
                        entry.get(CveImpactEntry_.vulnerabilityId), vulnerability.get(Vulnerability_.primaryId),
                        entry.get(CveImpactEntry_.classification), entry.get(CveImpactEntry_.decidedBy),
                        entry.get(CveImpactEntry_.reasoning), entry.get(CveImpactEntry_.evidenceJson), createdAt,
                        output.get(WorkflowOutput_.gitIntegrationId), output.get(WorkflowOutput_.botId),
                        output.get(WorkflowOutput_.repoOwner), output.get(WorkflowOutput_.repoName),
                        output.get(WorkflowOutput_.prNumber), scan.get(SecurityScan_.branch),
                        scan.get(SecurityScan_.commitSha)))
                .where(predicates)
                .orderBy(cb.desc(createdAt), cb.desc(entryId));
        return entityManager.createQuery(query).getResultList();
    }

    // ------------------------------------------------------------------ conditions

    private static List<Predicate> scans(CriteriaBuilder cb, Path<SecurityScan> scan,
                                         SecurityFilterForm filter, SecurityFilterForm.Window window) {
        List<Predicate> predicates = new ArrayList<>();
        predicates.add(cb.greaterThanOrEqualTo(scan.get(SecurityScan_.receivedAt), window.from()));
        predicates.add(cb.lessThan(scan.get(SecurityScan_.receivedAt), window.to()));
        predicates.addAll(filter.repositoryScope().predicates(cb, scan.get(SecurityScan_.botId), scan.get(SecurityScan_.repoOwner),
                scan.get(SecurityScan_.repoName)));
        if (filter.effectiveBranch() != null) {
            predicates.add(cb.equal(scan.get(SecurityScan_.branch), filter.effectiveBranch()));
        }
        return predicates;
    }

    private static List<Predicate> findings(CriteriaBuilder cb, Path<VulnerabilityOccurrence> occurrence,
                                            Path<Vulnerability> vulnerability, SecurityFilterForm filter) {
        List<Predicate> predicates = new ArrayList<>();
        VulnerabilitySeverity min = filter.minSeverity();
        if (min != null) {
            predicates.add(occurrence.get(VulnerabilityOccurrence_.severityReported).in(atLeast(min)));
        }
        if (filter.effectiveEcosystem() != null) {
            predicates.add(cb.equal(cb.lower(occurrence.get(VulnerabilityOccurrence_.ecosystem)),
                    filter.effectiveEcosystem()));
        }
        if (filter.effectiveQuery() != null) {
            predicates.add(search(cb, vulnerability, occurrence, filter.effectiveQuery()));
        }
        return predicates;
    }

    /** Matches the vulnerability ID, an alias or the package; {@code !} escapes the wildcards. */
    private static Predicate search(CriteriaBuilder cb, Path<Vulnerability> vulnerability,
                                    Path<VulnerabilityOccurrence> occurrence, String query) {
        String pattern = like(query);
        return cb.or(
                cb.like(cb.lower(vulnerability.get(Vulnerability_.primaryId)), pattern, '!'),
                cb.like(cb.lower(vulnerability.get(Vulnerability_.aliasesJson)), pattern, '!'),
                cb.like(cb.lower(occurrence.get(VulnerabilityOccurrence_.packageName)), pattern, '!'),
                cb.like(cb.lower(occurrence.get(VulnerabilityOccurrence_.packageNamespace)), pattern, '!'));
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
}
