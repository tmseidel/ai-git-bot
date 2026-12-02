package org.remus.giteabot.prworkflow.cveimpact;

import lombok.RequiredArgsConstructor;
import org.remus.giteabot.prworkflow.cveimpact.model.CveImpactReport;
import org.remus.giteabot.prworkflow.cveimpact.model.CveImpactRow;
import org.remus.giteabot.prworkflow.cveimpact.model.CveImpactScanInfo;
import org.remus.giteabot.prworkflow.cveimpact.model.ImpactDraft;
import org.remus.giteabot.prworkflow.cveimpact.model.OccurrenceView;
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
import org.remus.giteabot.security.model.ScanFinding;
import org.remus.giteabot.security.model.ScanRole;
import org.remus.giteabot.util.TextSupport;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Persistence of the {@code cve-impact} workflow: reads the stored scans as {@link OccurrenceView}s
 * for the comparison, stores its result as a {@link WorkflowOutput} with one
 * {@link CveImpactEntry} per classified finding, and loads a stored output back as the
 * {@link CveImpactReport} the comment is rendered from.
 */
@Service
@RequiredArgsConstructor
public class CveImpactRecorder {

    static final String STAGE = "comparison";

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

    /** A stored output. */
    public record StoredOutput(Long id, String reference) {
    }

    /** The scans received for a run, by role. */
    @Transactional(readOnly = true)
    public List<SecurityScan> scansOfRun(Long runId) {
        return scanRepository.findByPrWorkflowRunId(runId);
    }

    /** The newest scan of a commit in a role, received by any earlier run of this repository. */
    @Transactional(readOnly = true)
    public Optional<SecurityScan> latestScanOf(Long gitIntegrationId, String owner, String repo,
                                               ScanRole role, String commitSha) {
        if (commitSha == null) {
            return Optional.empty();
        }
        return scanRepository.findByCommit(gitIntegrationId, owner, repo, role, commitSha, PageRequest.of(0, 1))
                .stream().findFirst();
    }

    /** The findings of a scan with their catalogue IDs. */
    @Transactional(readOnly = true)
    public List<OccurrenceView> occurrences(Long scanId) {
        List<VulnerabilityOccurrence> rows = occurrenceRepository.findByScanIdOrderByIdAsc(scanId);
        Map<Long, Vulnerability> catalogue = vulnerabilityRepository.findAllById(
                        rows.stream().map(VulnerabilityOccurrence::getVulnerabilityId).collect(Collectors.toSet()))
                .stream().collect(Collectors.toMap(Vulnerability::getId, Function.identity()));
        List<OccurrenceView> views = new ArrayList<>(rows.size());
        for (VulnerabilityOccurrence row : rows) {
            Vulnerability vulnerability = catalogue.get(row.getVulnerabilityId());
            Set<String> ids = new LinkedHashSet<>();
            if (vulnerability != null) {
                ids.add(vulnerability.getPrimaryId());
                ids.addAll(SecurityScanImportService.aliases(vulnerability));
            }
            views.add(new OccurrenceView(row.getId(), row.getVulnerabilityId(), ids,
                    ScanFinding.packageKey(row.getEcosystem(), row.getPackageNamespace(), row.getPackageName()),
                    row.getPackageName(), row.getManifestPath(), row.getInstalledVersion(),
                    row.getSeverityReported()));
        }
        return views;
    }

    /**
     * Stores the comparison result: reserves the output reference, writes one entry per draft
     * (ordinals from 1 in the drafts' order) and links both scans to the output.
     */
    @Transactional
    public StoredOutput record(OutputScope scope, List<ImpactDraft> drafts, List<Long> scanIds) {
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
        List<CveImpactEntry> entries = new ArrayList<>(drafts.size());
        for (ImpactDraft draft : drafts) {
            CveImpactEntry entry = new CveImpactEntry();
            entry.setWorkflowOutputId(output.getId());
            entry.setOrdinal(ordinal++);
            entry.setVulnerabilityId(draft.vulnerabilityId());
            entry.setBaseOccurrenceId(draft.baseOccurrenceId());
            entry.setHeadOccurrenceId(draft.headOccurrenceId());
            entry.setClassification(draft.classification());
            entry.setDecidedBy(draft.decidedBy());
            entry.setReasoning(TextSupport.fitWithin(draft.reasoning(), CveImpactEntry.MAX_REASONING_CHARS, "…"));
            entries.add(entry);
        }
        entryRepository.saveAll(entries);
        if (!scanIds.isEmpty()) {
            scanRepository.linkToOutput(scanIds, output.getId());
        }
        return new StoredOutput(output.getId(), output.getReference());
    }

    /** Loads a stored output as the report the comment is rendered from. */
    @Transactional(readOnly = true)
    public CveImpactReport load(Long outputId, Long baseScanId, Long headScanId) {
        WorkflowOutput output = outputRepository.findById(outputId).orElseThrow(
                () -> new IllegalArgumentException("Unknown workflow output id=" + outputId));
        List<CveImpactEntry> entries = entryRepository.findByWorkflowOutputIdOrderByOrdinalAsc(outputId);
        Map<Long, Vulnerability> catalogue = vulnerabilityRepository.findAllById(
                        entries.stream().map(CveImpactEntry::getVulnerabilityId).collect(Collectors.toSet()))
                .stream().collect(Collectors.toMap(Vulnerability::getId, Function.identity()));
        Set<Long> occurrenceIds = new LinkedHashSet<>();
        for (CveImpactEntry entry : entries) {
            if (entry.getBaseOccurrenceId() != null) {
                occurrenceIds.add(entry.getBaseOccurrenceId());
            }
            if (entry.getHeadOccurrenceId() != null) {
                occurrenceIds.add(entry.getHeadOccurrenceId());
            }
        }
        Map<Long, VulnerabilityOccurrence> occurrences = occurrenceRepository.findAllById(occurrenceIds).stream()
                .collect(Collectors.toMap(VulnerabilityOccurrence::getId, Function.identity()));

        List<CveImpactRow> rows = new ArrayList<>(entries.size());
        for (CveImpactEntry entry : entries) {
            Vulnerability vulnerability = catalogue.get(entry.getVulnerabilityId());
            VulnerabilityOccurrence base = occurrences.get(entry.getBaseOccurrenceId());
            VulnerabilityOccurrence head = occurrences.get(entry.getHeadOccurrenceId());
            VulnerabilityOccurrence any = head != null ? head : base;
            List<String> references = vulnerability == null ? List.of()
                    : SecurityScanImportService.fromJson(vulnerability.getReferencesJson());
            List<String> fixed = any == null ? List.of()
                    : SecurityScanImportService.fromJson((base != null ? base : head).getFixedVersionsJson());
            rows.add(new CveImpactRow(
                    output.getReference() + "-V" + entry.getOrdinal(),
                    entry.getClassification(),
                    entry.getDecidedBy(),
                    vulnerability == null ? "(unknown)" : vulnerability.getPrimaryId(),
                    vulnerability == null ? List.of() : SecurityScanImportService.aliases(vulnerability),
                    vulnerability == null ? null : vulnerability.getTitle(),
                    vulnerability == null ? null : vulnerability.getSeverity(),
                    references.isEmpty() ? null : references.getFirst(),
                    any == null ? "(unknown)" : displayName(any),
                    any == null ? "(unknown)" : any.getManifestPath(),
                    base == null ? null : base.getInstalledVersion(),
                    head == null ? null : head.getInstalledVersion(),
                    fixed,
                    entry.getReasoning()));
        }
        String previous = outputRepository.findByScope(output.getGitIntegrationId(), output.getBotId(),
                        output.getRepoOwner(), output.getRepoName(), output.getPrNumber(), CveImpactWorkflow.KEY,
                        PageRequest.of(0, 2)).stream()
                .filter(o -> !o.getId().equals(output.getId()) && o.getId() < output.getId())
                .map(WorkflowOutput::getReference)
                .findFirst().orElse(null);
        return new CveImpactReport(output.getReference(), output.getPrNumber(),
                scanInfo(baseScanId), scanInfo(headScanId), rows, previous);
    }

    private CveImpactScanInfo scanInfo(Long scanId) {
        SecurityScan scan = scanId == null ? null : scanRepository.findById(scanId).orElse(null);
        if (scan == null) {
            return null;
        }
        return new CveImpactScanInfo(scan.getId(), scan.getExpectedCommitSha(), scan.getCommitMatches(),
                scan.getToolName(), scan.getToolVersion(), scan.getReportFormat(), scan.getStatus(),
                scan.getFindingCount(), scan.getSkippedCount());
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
