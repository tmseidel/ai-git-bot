package org.remus.giteabot.prworkflow.cveimpact;

import lombok.extern.slf4j.Slf4j;
import org.remus.giteabot.admin.BotRepository;
import org.remus.giteabot.admin.entity.Bot;
import org.remus.giteabot.prworkflow.PrWorkflowRunService;
import org.remus.giteabot.prworkflow.config.WorkflowSelectionService;
import org.remus.giteabot.prworkflow.cveimpact.model.ReportIntakeResult;
import org.remus.giteabot.prworkflow.deployment.CiActionCveReportStrategy;
import org.remus.giteabot.prworkflow.deployment.DeploymentCallbackNotifier;
import org.remus.giteabot.prworkflow.deployment.model.DeploymentStatus;
import org.remus.giteabot.prworkflow.entity.PrWorkflowRun;
import org.remus.giteabot.security.SecurityScanImportService;
import org.remus.giteabot.security.SecurityScanRepository;
import org.remus.giteabot.security.model.ParsedScanReport;
import org.remus.giteabot.security.model.ScanImportRequest;
import org.remus.giteabot.security.model.ScanImportResult;
import org.remus.giteabot.security.model.ScanParseOptions;
import org.remus.giteabot.security.model.ScanRole;
import org.remus.giteabot.security.report.ScanReportException;
import org.remus.giteabot.security.report.ScanReportParsers;
import org.remus.giteabot.util.Digests;
import org.springframework.context.annotation.Lazy;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.EnumSet;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Receives the scan reports a {@code cve-impact} CI job uploads ({@link SecurityReportController}):
 * authenticates the upload with the run's callback secret (and the optional HMAC signature),
 * enforces the size limit, parses the report and imports it. Once both roles are stored it wakes
 * the waiting workflow run.
 *
 * <p>The rules mirror {@code WorkflowCallbackController}: per-run secret compared in constant time,
 * {@code X-AI-Bot-Signature: sha256=<hex>} verified when present, and no change to terminal runs.</p>
 */
@Slf4j
@Service
public class CveReportIntakeService {

    static final long DEFAULT_MAX_REPORT_BYTES = 10L * 1024 * 1024;
    static final long MIN_MAX_REPORT_BYTES = 1024L * 1024;
    static final long ABSOLUTE_MAX_REPORT_BYTES = 50L * 1024 * 1024;

    private final PrWorkflowRunService runService;
    private final BotRepository botRepository;
    private final WorkflowSelectionService selectionService;
    private final ScanReportParsers parsers;
    private final SecurityScanImportService importService;
    private final SecurityScanRepository scanRepository;
    private final DeploymentCallbackNotifier callbackNotifier;

    public CveReportIntakeService(PrWorkflowRunService runService,
                                  BotRepository botRepository,
                                  @Lazy WorkflowSelectionService selectionService,
                                  ScanReportParsers parsers,
                                  SecurityScanImportService importService,
                                  SecurityScanRepository scanRepository,
                                  DeploymentCallbackNotifier callbackNotifier) {
        this.runService = runService;
        this.botRepository = botRepository;
        this.selectionService = selectionService;
        this.parsers = parsers;
        this.importService = importService;
        this.scanRepository = scanRepository;
        this.callbackNotifier = callbackNotifier;
    }

    /** The run when {@code secret} is its callback secret; empty for unknown runs and wrong secrets. */
    public Optional<PrWorkflowRun> authenticate(Long runId, String secret) {
        PrWorkflowRun run;
        try {
            run = runService.getById(runId);
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
        return constantTimeEquals(run.getCallbackSecret(), secret) ? Optional.of(run) : Optional.empty();
    }

    /** Upper bound for one report of this run: the workflow's {@code maxReportBytes}, clamped. */
    public long maxReportBytes(PrWorkflowRun run) {
        Bot bot = botRepository.findById(run.getBotId()).orElse(null);
        if (bot == null || bot.getWorkflowConfiguration() == null) {
            return DEFAULT_MAX_REPORT_BYTES;
        }
        Map<String, Object> params = selectionService.resolveParams(bot.getWorkflowConfiguration().getId(),
                CveImpactWorkflow.KEY);
        Object raw = params.get(CveImpactParam.MAX_REPORT_BYTES.key());
        long value = raw instanceof Number n ? n.longValue() : DEFAULT_MAX_REPORT_BYTES;
        return Math.clamp(value, MIN_MAX_REPORT_BYTES, ABSOLUTE_MAX_REPORT_BYTES);
    }

    /**
     * Handles one authenticated upload.
     *
     * @param run       the authenticated run
     * @param roleParam the {@code role} query parameter
     * @param signature the {@code X-AI-Bot-Signature} header; may be {@code null}
     * @param body      the complete body (already bounded by {@link #maxReportBytes})
     * @param basePath  the optional {@code basePath} query parameter
     */
    public ReportIntakeResult accept(PrWorkflowRun run, String roleParam, String signature, byte[] body,
                                     String basePath) {
        if (signature != null && !signature.isBlank() && !verifySignature(signature, body, run.getCallbackSecret())) {
            log.warn("Rejected CVE report for run id={} - signature mismatch", run.getId());
            return ReportIntakeResult.of(ReportIntakeResult.Status.UNAUTHORIZED, "Unauthorized");
        }
        Optional<ScanRole> role = ScanRole.parse(roleParam);
        if (role.isEmpty()) {
            return ReportIntakeResult.of(ReportIntakeResult.Status.BAD_REQUEST,
                    "Query parameter 'role' must be 'base' or 'head'");
        }
        if (!CveImpactWorkflow.KEY.equals(run.getWorkflowKey())) {
            return ReportIntakeResult.of(ReportIntakeResult.Status.BAD_REQUEST,
                    "Run " + run.getId() + " is not a cve-impact run");
        }
        Optional<CiActionCveReportStrategy.PinnedCommits> pinned =
                CiActionCveReportStrategy.pinnedCommits(run.getDeploymentHandleJson());
        if (pinned.isEmpty()) {
            return ReportIntakeResult.of(ReportIntakeResult.Status.CONFLICT,
                    "Run " + run.getId() + " has not dispatched a CVE scan");
        }
        Bot bot = botRepository.findByIdWithIntegrations(run.getBotId()).orElse(null);
        if (bot == null || bot.getGitIntegration() == null) {
            return ReportIntakeResult.of(ReportIntakeResult.Status.CONFLICT, "The run's bot no longer exists");
        }
        String expectedSha = role.get() == ScanRole.BASE ? pinned.get().baseSha() : pinned.get().headSha();
        ScanImportRequest request = new ScanImportRequest(bot.getGitIntegration().getId(), bot.getId(),
                run.getRepoOwner(), run.getRepoName(), null, run.getPrNumber(), run.getId(), role.get(),
                expectedSha, Digests.sha256Hex(body));

        // A re-sent report is answered from what is stored, even once the run has finished.
        Optional<ScanImportResult> existing = importService.existing(request);
        if (existing.isPresent()) {
            return toResult(existing.get());
        }
        if (run.getStatus() != null && run.getStatus().isTerminal()) {
            return ReportIntakeResult.of(ReportIntakeResult.Status.CONFLICT, "Run is already terminal");
        }

        ParsedScanReport report;
        try {
            report = parsers.parse(body, new ScanParseOptions(ScanParseOptions.DEFAULT_MAX_FINDINGS,
                    basePath == null || basePath.isBlank() ? null : basePath));
        } catch (ScanReportException e) {
            return ReportIntakeResult.of(ReportIntakeResult.Status.BAD_REQUEST, e.getMessage());
        }

        ScanImportResult imported;
        try {
            imported = importService.importReport(request, report);
        } catch (DataIntegrityViolationException e) {
            // The other role's upload created the same catalogue row (or this role) concurrently:
            // the retry finds the committed rows.
            log.debug("Retrying CVE report import for run id={} after a concurrent insert: {}",
                    run.getId(), e.getMessage());
            imported = importService.importReport(request, report);
        }
        ReportIntakeResult result = toResult(imported);
        if (imported.outcome() == ScanImportResult.Outcome.CREATED && bothRolesReceived(run.getId())) {
            boolean delivered = callbackNotifier.notifyResult(run.getId(),
                    new DeploymentCallbackNotifier.CallbackResult(DeploymentStatus.READY, null, null));
            log.info("Both CVE reports received for run id={} (delivered-to-thread={})", run.getId(), delivered);
        }
        return result;
    }

    private boolean bothRolesReceived(Long runId) {
        Set<ScanRole> roles = EnumSet.noneOf(ScanRole.class);
        scanRepository.findByPrWorkflowRunId(runId).forEach(scan -> roles.add(scan.getRole()));
        return roles.containsAll(EnumSet.allOf(ScanRole.class));
    }

    private static ReportIntakeResult toResult(ScanImportResult imported) {
        return switch (imported.outcome()) {
            case CREATED -> new ReportIntakeResult(ReportIntakeResult.Status.ACCEPTED, imported.scanId(),
                    imported.findings(), null);
            case DUPLICATE -> new ReportIntakeResult(ReportIntakeResult.Status.ALREADY_RECEIVED, imported.scanId(),
                    imported.findings(), null);
            case CONFLICT -> ReportIntakeResult.of(ReportIntakeResult.Status.CONFLICT,
                    "A different report was already received for this role");
        };
    }

    static boolean constantTimeEquals(String expected, String provided) {
        if (expected == null || provided == null) {
            return false;
        }
        return MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8), provided.getBytes(StandardCharsets.UTF_8));
    }

    /** Verifies {@code sha256=<hex>} (prefix optional) as the HMAC-SHA256 of the raw body. */
    static boolean verifySignature(String header, byte[] body, String secret) {
        if (header == null || secret == null) {
            return false;
        }
        String provided = header.strip();
        if (provided.startsWith("sha256=")) {
            provided = provided.substring(7);
        }
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            String expected = HexFormat.of().formatHex(mac.doFinal(body == null ? new byte[0] : body));
            return constantTimeEquals(expected, provided.toLowerCase(Locale.ROOT));
        } catch (Exception e) {
            return false;
        }
    }
}
