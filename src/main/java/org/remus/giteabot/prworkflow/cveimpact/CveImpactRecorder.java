package org.remus.giteabot.prworkflow.cveimpact;

import lombok.RequiredArgsConstructor;
import org.remus.giteabot.prworkflow.cveimpact.model.CandidateMatch;
import org.remus.giteabot.prworkflow.cveimpact.model.CandidateSelection;
import org.remus.giteabot.prworkflow.cveimpact.model.CveImpactReport;
import org.remus.giteabot.prworkflow.cveimpact.model.CveImpactRow;
import org.remus.giteabot.prworkflow.cveimpact.model.CveImpactScanInfo;
import org.remus.giteabot.prworkflow.cveimpact.model.ImpactCandidate;
import org.remus.giteabot.prworkflow.cveimpact.model.ImpactVerdict;
import org.remus.giteabot.repository.model.PostReviewAction;
import org.remus.giteabot.review.structured.ReferenceAllocator;
import org.remus.giteabot.review.structured.WorkflowOutputRepository;
import org.remus.giteabot.review.structured.entity.WorkflowOutput;
import org.remus.giteabot.review.structured.model.ReferenceNamespace;
import org.remus.giteabot.security.CveImpactEntryRepository;
import org.remus.giteabot.security.SecurityScanImportService;
import org.remus.giteabot.security.SecurityScanRepository;
import org.remus.giteabot.security.VulnerabilityOccurrenceRepository;
import org.remus.giteabot.security.VulnerabilityRepository;
import org.remus.giteabot.security.entity.CveImpactEntry;
import org.remus.giteabot.security.entity.SecurityScan;
import org.remus.giteabot.security.entity.Vulnerability;
import org.remus.giteabot.security.entity.VulnerabilityOccurrence;
import org.remus.giteabot.security.model.EvidenceLocation;
import org.remus.giteabot.security.model.EvidenceSide;
import org.remus.giteabot.security.model.ImpactDecider;
import org.remus.giteabot.security.model.VulnerabilitySeverity;
import org.remus.giteabot.util.TextSupport;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Persistence of the {@code cve-impact} workflow: reads the head scan's findings as
 * {@link ImpactCandidate}s, stores a run as a {@link WorkflowOutput} with one {@link CveImpactEntry}
 * per candidate, applies the AI verdicts, and loads a stored output back as the
 * {@link CveImpactReport} the comment is rendered from.
 */
@Service
@RequiredArgsConstructor
public class CveImpactRecorder {

    static final String STAGE = "assessment";

    /** Reasoning of a candidate before (or without) an AI verdict. */
    static final String NOT_ASSESSED = "Not assessed by the AI.";

    private static final ObjectMapper JSON = new ObjectMapper();

    private final ReferenceAllocator referenceAllocator;
    private final WorkflowOutputRepository outputRepository;
    private final CveImpactEntryRepository entryRepository;
    private final SecurityScanRepository scanRepository;
    private final VulnerabilityRepository vulnerabilityRepository;
    private final VulnerabilityOccurrenceRepository occurrenceRepository;

    /** Where an output belongs. */
    public record OutputScope(Long gitIntegrationId, Long botId, String repoOwner, String repoName,
                              String providerRepositoryId, long prNumber, Long prWorkflowRunId,
                              String prAuthor, String prTitle) {
    }

    /**
     * A stored output.
     *
     * @param selection the candidates under their stored references
     */
    public record StoredOutput(Long id, String reference, CandidateSelection selection) {
    }

    /** The scan uploaded for a run; empty until the report arrived. */
    @Transactional(readOnly = true)
    public Optional<SecurityScan> scanOfRun(Long runId) {
        return scanRepository.findByPrWorkflowRunId(runId);
    }

    /**
     * Whether the latest review action the workflow posted on this pull request — for another scan —
     * requested changes.
     */
    @Transactional(readOnly = true)
    public boolean changeRequestPending(OutputScope scope, Long scanId) {
        List<PostReviewAction> decisions = scanRepository.formalDecisionsOfPullRequest(scope.gitIntegrationId(),
                scope.botId(), scope.repoOwner(), scope.repoName(), scope.prNumber(), scanId);
        return !decisions.isEmpty() && decisions.getFirst() == PostReviewAction.REQUEST_CHANGES;
    }

    /** Records the review action posted for a scan. */
    @Transactional
    public void recordDecision(Long scanId, PostReviewAction action) {
        scanRepository.recordFormalDecision(scanId, action);
    }

    /** Every finding of a scan with its catalogue data, in scan order (no references yet). */
    @Transactional(readOnly = true)
    public List<ImpactCandidate> findings(Long scanId) {
        List<VulnerabilityOccurrence> rows = occurrenceRepository.findByScanIdOrderByIdAsc(scanId);
        Map<Long, Vulnerability> catalogue = catalogue(rows.stream().map(VulnerabilityOccurrence::getVulnerabilityId)
                .toList());
        List<ImpactCandidate> findings = new ArrayList<>(rows.size());
        int position = 0;
        for (VulnerabilityOccurrence row : rows) {
            Vulnerability vulnerability = catalogue.get(row.getVulnerabilityId());
            position++;
            if (vulnerability == null) {
                continue;
            }
            findings.add(new ImpactCandidate(row.getId(), vulnerability.getId(), null, position,
                    vulnerability.getPrimaryId(), SecurityScanImportService.aliases(vulnerability),
                    vulnerability.getTitle(), vulnerability.getSeverity(), row.getEcosystem(),
                    row.getPackageNamespace(), row.getPackageName(), row.getInstalledVersion(),
                    row.getManifestPath()));
        }
        return findings;
    }

    /**
     * Stores a run: reserves the output reference, writes one entry per candidate — the selected ones
     * first, as "not assessed" until a verdict replaces it, then those over the limit as
     * {@code NOT_ANALYSED} with {@code overLimitReason} — and links the scan to the output.
     */
    @Transactional
    public StoredOutput record(OutputScope scope, Long scanId, CandidateSelection selection, String overLimitReason) {
        WorkflowOutput output = new WorkflowOutput();
        output.setReference(referenceAllocator.next(ReferenceNamespace.OUTPUT));
        output.setGitIntegrationId(scope.gitIntegrationId());
        output.setBotId(scope.botId());
        output.setRepoOwner(scope.repoOwner());
        output.setRepoName(scope.repoName());
        output.setProviderRepositoryId(TextSupport.truncate(scope.providerRepositoryId(), 255));
        output.setPrNumber(scope.prNumber());
        output.setWorkflowKey(CveImpactWorkflow.KEY);
        output.setStage(STAGE);
        output.setPrWorkflowRunId(scope.prWorkflowRunId());
        output.setPrAuthor(TextSupport.truncate(scope.prAuthor(), 255));
        output.setPrTitle(TextSupport.truncate(scope.prTitle(), 512));
        output.setInvocationId(UUID.randomUUID().toString());
        output = outputRepository.save(output);

        int ordinal = 1;
        List<CveImpactEntry> entries = new ArrayList<>();
        List<CandidateMatch> selected = new ArrayList<>();
        for (CandidateMatch match : selection.selected()) {
            ImpactCandidate stored = match.candidate().withReference(output.getReference() + "-V" + ordinal, ordinal);
            entries.add(entry(output.getId(), ordinal++, stored, ImpactVerdict.notAssessed(NOT_ASSESSED)));
            selected.add(new CandidateMatch(stored, match.referencingLines()));
        }
        List<ImpactCandidate> overLimit = new ArrayList<>();
        for (ImpactCandidate candidate : selection.overLimit()) {
            ImpactCandidate stored = candidate.withReference(output.getReference() + "-V" + ordinal, ordinal);
            entries.add(entry(output.getId(), ordinal++, stored, ImpactVerdict.overLimit(overLimitReason)));
            overLimit.add(stored);
        }
        entryRepository.saveAll(entries);
        if (scanId != null) {
            scanRepository.linkToOutput(scanId, output.getId());
        }
        return new StoredOutput(output.getId(), output.getReference(), new CandidateSelection(selected, overLimit));
    }

    private static CveImpactEntry entry(Long outputId, int ordinal, ImpactCandidate candidate, ImpactVerdict pending) {
        CveImpactEntry entry = new CveImpactEntry();
        entry.setWorkflowOutputId(outputId);
        entry.setOrdinal(ordinal);
        entry.setVulnerabilityId(candidate.catalogueId());
        entry.setOccurrenceId(candidate.occurrenceId());
        entry.setClassification(pending.classification());
        entry.setDecidedBy(pending.decidedBy());
        entry.setReasoning(TextSupport.fitWithin(pending.reasoning(), CveImpactEntry.MAX_REASONING_CHARS, "…"));
        return entry;
    }

    /** The public references of all entries of an output. */
    @Transactional(readOnly = true)
    public List<String> entryReferences(Long outputId) {
        WorkflowOutput output = output(outputId);
        return entryRepository.findByWorkflowOutputIdOrderByOrdinalAsc(outputId).stream()
                .map(e -> output.getReference() + "-V" + e.getOrdinal()).toList();
    }

    /**
     * Replaces the pending state of candidates with their verdicts. Only entries no AI verdict was
     * stored for yet are touched.
     *
     * @param verdicts verdict by entry reference ({@code O1234-V3})
     */
    @Transactional
    public void applyVerdicts(Long outputId, Map<String, ImpactVerdict> verdicts) {
        if (verdicts.isEmpty()) {
            return;
        }
        WorkflowOutput output = output(outputId);
        List<CveImpactEntry> changed = new ArrayList<>();
        for (CveImpactEntry entry : entryRepository.findByWorkflowOutputIdOrderByOrdinalAsc(outputId)) {
            ImpactVerdict verdict = verdicts.get(output.getReference() + "-V" + entry.getOrdinal());
            if (verdict == null || entry.getDecidedBy() == ImpactDecider.AI) {
                continue;
            }
            entry.setClassification(verdict.classification());
            entry.setDecidedBy(verdict.decidedBy());
            entry.setReasoning(TextSupport.fitWithin(verdict.reasoning(), CveImpactEntry.MAX_REASONING_CHARS, "…"));
            entry.setEvidenceJson(evidenceToJson(verdict.evidence()));
            changed.add(entry);
        }
        entryRepository.saveAll(changed);
    }

    static String evidenceToJson(List<EvidenceLocation> evidence) {
        if (evidence == null || evidence.isEmpty()) {
            return null;
        }
        ArrayNode array = JSON.createArrayNode();
        for (EvidenceLocation location : evidence) {
            array.addObject().put("path", location.path()).put("line", location.line())
                    .put("side", location.side().name());
        }
        return JSON.writeValueAsString(array);
    }

    /** The stored evidence of a verdict; an unreadable value is no evidence. */
    public static List<EvidenceLocation> evidenceFromJson(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            List<EvidenceLocation> out = new ArrayList<>();
            for (JsonNode node : JSON.readTree(json)) {
                EvidenceSide side = EvidenceSide.parse(node.path("side").asString("HEAD")).orElse(EvidenceSide.HEAD);
                out.add(new EvidenceLocation(node.path("path").asString(""), node.path("line").asInt(0), side));
            }
            return out;
        } catch (RuntimeException e) {
            return List.of();
        }
    }

    /** Loads a stored output as the report the comment is rendered from. */
    @Transactional(readOnly = true)
    public CveImpactReport load(Long outputId, Long scanId) {
        WorkflowOutput output = output(outputId);
        List<CveImpactEntry> entries = entryRepository.findByWorkflowOutputIdOrderByOrdinalAsc(outputId);
        Map<Long, Vulnerability> catalogue = catalogue(entries.stream().map(CveImpactEntry::getVulnerabilityId).toList());
        Map<Long, VulnerabilityOccurrence> occurrences = occurrenceRepository.findAllById(entries.stream()
                        .map(CveImpactEntry::getOccurrenceId).filter(Objects::nonNull).toList())
                .stream().collect(Collectors.toMap(VulnerabilityOccurrence::getId, Function.identity()));

        List<CveImpactRow> rows = new ArrayList<>(entries.size());
        for (CveImpactEntry entry : entries) {
            Vulnerability vulnerability = catalogue.get(entry.getVulnerabilityId());
            VulnerabilityOccurrence occurrence = occurrences.get(entry.getOccurrenceId());
            List<String> references = vulnerability == null ? List.of()
                    : SecurityScanImportService.fromJson(vulnerability.getReferencesJson());
            rows.add(new CveImpactRow(
                    output.getReference() + "-V" + entry.getOrdinal(),
                    entry.getClassification(),
                    entry.getDecidedBy(),
                    vulnerability == null ? "(unknown)" : vulnerability.getPrimaryId(),
                    vulnerability == null ? List.of() : SecurityScanImportService.aliases(vulnerability),
                    vulnerability == null ? null : vulnerability.getTitle(),
                    vulnerability == null ? null : vulnerability.getSeverity(),
                    references.isEmpty() ? null : references.getFirst(),
                    occurrence == null ? "(unknown)" : displayName(occurrence),
                    occurrence == null ? "(unknown)" : occurrence.getManifestPath(),
                    occurrence == null ? null : occurrence.getInstalledVersion(),
                    occurrence == null ? List.of()
                            : SecurityScanImportService.fromJson(occurrence.getFixedVersionsJson()),
                    entry.getReasoning(),
                    evidenceFromJson(entry.getEvidenceJson())));
        }
        String previous = outputRepository.findByScope(output.getGitIntegrationId(), output.getBotId(),
                        output.getRepoOwner(), output.getRepoName(), output.getPrNumber(), CveImpactWorkflow.KEY,
                        PageRequest.of(0, 2)).stream()
                .filter(o -> !o.getId().equals(output.getId()) && o.getId() < output.getId())
                .map(WorkflowOutput::getReference)
                .findFirst().orElse(null);
        return new CveImpactReport(output.getReference(), output.getPrNumber(), scanInfo(scanId), figures(scanId),
                rows, previous);
    }

    /** Findings of a scan by reported severity. */
    private Map<VulnerabilitySeverity, Integer> figures(Long scanId) {
        Map<VulnerabilitySeverity, Integer> figures = new EnumMap<>(VulnerabilitySeverity.class);
        if (scanId == null) {
            return figures;
        }
        for (VulnerabilityOccurrence occurrence : occurrenceRepository.findByScanIdOrderByIdAsc(scanId)) {
            VulnerabilitySeverity severity = occurrence.getSeverityReported() == null
                    ? VulnerabilitySeverity.UNKNOWN : occurrence.getSeverityReported();
            figures.merge(severity, 1, Integer::sum);
        }
        return figures;
    }

    private CveImpactScanInfo scanInfo(Long scanId) {
        SecurityScan scan = scanId == null ? null : scanRepository.findById(scanId).orElse(null);
        if (scan == null) {
            return null;
        }
        return new CveImpactScanInfo(scan.getId(), scan.getBranch(), scan.getCommitSha(), scan.getCommitMatches(),
                scan.getToolName(), scan.getToolVersion(), scan.getReportFormat(), scan.getStatus(),
                scan.getFindingCount(), scan.getSkippedCount());
    }

    private WorkflowOutput output(Long outputId) {
        return outputRepository.findById(outputId).orElseThrow(
                () -> new IllegalArgumentException("Unknown workflow output id=" + outputId));
    }

    private Map<Long, Vulnerability> catalogue(List<Long> ids) {
        return vulnerabilityRepository.findAllById(ids.stream().distinct().toList()).stream()
                .collect(Collectors.toMap(Vulnerability::getId, Function.identity()));
    }

    private static String displayName(VulnerabilityOccurrence occurrence) {
        String namespace = occurrence.getPackageNamespace();
        if (namespace == null || namespace.isBlank()) {
            return occurrence.getPackageName();
        }
        return namespace + ("maven".equalsIgnoreCase(occurrence.getEcosystem()) ? ":" : "/")
                + occurrence.getPackageName();
    }
}
