package org.remus.giteabot.prworkflow.cveimpact;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.remus.giteabot.admin.BotRepository;
import org.remus.giteabot.admin.entity.Bot;
import org.remus.giteabot.admin.entity.GitIntegration;
import org.remus.giteabot.prworkflow.PrWorkflowRunService;
import org.remus.giteabot.prworkflow.config.WorkflowSelectionService;
import org.remus.giteabot.prworkflow.deployment.DeploymentCallbackNotifier;
import org.remus.giteabot.prworkflow.deployment.model.DeploymentStatus;
import org.remus.giteabot.prworkflow.entity.PrWorkflowRun;
import org.remus.giteabot.prworkflow.model.PrWorkflowRunStatus;
import org.remus.giteabot.security.SecurityScanImportService;
import org.remus.giteabot.security.SecurityScanRepository;
import org.remus.giteabot.security.entity.SecurityScan;
import org.remus.giteabot.security.model.ScanImportRequest;
import org.remus.giteabot.security.model.ScanImportResult;
import org.remus.giteabot.security.model.ScanRole;
import org.remus.giteabot.security.report.CycloneDxScanReportParser;
import org.remus.giteabot.security.report.OsvJsonScanReportParser;
import org.remus.giteabot.security.report.SarifScanReportParser;
import org.remus.giteabot.security.report.ScanReportParsers;
import org.remus.giteabot.security.report.ScanReportParsersTestFixtures;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Response codes and the wake-up rule of {@code POST /api/workflow-report/{runId}/{secret}}. */
class SecurityReportControllerTest {

    private static final String SECRET = "s3cret";
    private static final String HANDLE = "{\"strategy\":\"CI_ACTION_CVE_REPORT\",\"baseSha\":\"aaa1111\","
            + "\"headSha\":\"bbb2222\"}";

    private PrWorkflowRunService runService;
    private BotRepository botRepository;
    private SecurityScanImportService importService;
    private SecurityScanRepository scanRepository;
    private DeploymentCallbackNotifier notifier;
    private SecurityReportController controller;
    private PrWorkflowRun run;
    private final List<SecurityScan> stored = new ArrayList<>();

    @BeforeEach
    void setUp() {
        runService = mock(PrWorkflowRunService.class);
        botRepository = mock(BotRepository.class);
        importService = mock(SecurityScanImportService.class);
        scanRepository = mock(SecurityScanRepository.class);
        notifier = mock(DeploymentCallbackNotifier.class);
        WorkflowSelectionService selectionService = mock(WorkflowSelectionService.class);
        ScanReportParsers parsers = new ScanReportParsers(List.of(new SarifScanReportParser(),
                new CycloneDxScanReportParser(), new OsvJsonScanReportParser()));
        CveReportIntakeService intake = new CveReportIntakeService(runService, botRepository, selectionService,
                parsers, importService, scanRepository, notifier);
        controller = new SecurityReportController(intake);

        run = new PrWorkflowRun();
        run.setId(42L);
        run.setBotId(7L);
        run.setRepoOwner("acme");
        run.setRepoName("web");
        run.setPrNumber(5L);
        run.setWorkflowKey(CveImpactWorkflow.KEY);
        run.setStatus(PrWorkflowRunStatus.WAITING_DEPLOY);
        run.setCallbackSecret(SECRET);
        run.setDeploymentHandleJson(HANDLE);
        when(runService.getById(42L)).thenReturn(run);
        when(runService.getById(999L)).thenThrow(new IllegalArgumentException("unknown"));

        Bot bot = new Bot();
        bot.setId(7L);
        GitIntegration integration = new GitIntegration();
        integration.setId(3L);
        bot.setGitIntegration(integration);
        when(botRepository.findById(7L)).thenReturn(Optional.of(bot));
        when(botRepository.findByIdWithIntegrations(7L)).thenReturn(Optional.of(bot));

        when(importService.existing(any())).thenReturn(Optional.empty());
        when(importService.importReport(any(), any())).thenAnswer(invocation -> {
            ScanImportRequest request = invocation.getArgument(0);
            SecurityScan scan = new SecurityScan();
            scan.setId(100L + stored.size());
            scan.setRole(request.role());
            stored.add(scan);
            return new ScanImportResult(ScanImportResult.Outcome.CREATED, scan.getId(), 2);
        });
        when(scanRepository.findByPrWorkflowRunId(42L)).thenAnswer(invocation -> List.copyOf(stored));
    }

    private ResponseEntity<Map<String, Object>> upload(Long runId, String secret, String role, byte[] body,
                                                       String signature) throws IOException {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/workflow-report");
        request.setContent(body);
        return controller.upload(runId, secret, role, null, signature, request);
    }

    private static byte[] trivy() throws IOException {
        return ScanReportParsersTestFixtures.fixture("trivy.sarif.json");
    }

    @Test
    void wrongSecretOrUnknownRunIs401() throws IOException {
        assertThat(upload(42L, "nope", "base", trivy(), null).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(upload(999L, SECRET, "base", trivy(), null).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        verify(importService, never()).importReport(any(), any());
    }

    @Test
    void aWrongSignatureIs401AndARightOneIsAccepted() throws Exception {
        assertThat(upload(42L, SECRET, "base", trivy(), "sha256=00").getStatusCode())
                .isEqualTo(HttpStatus.UNAUTHORIZED);

        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        String signature = "sha256=" + HexFormat.of().formatHex(mac.doFinal(trivy()));
        assertThat(upload(42L, SECRET, "base", trivy(), signature).getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
    }

    @Test
    void aNewReportIs202WithScanIdAndFindings() throws IOException {
        ResponseEntity<Map<String, Object>> response = upload(42L, SECRET, "head", trivy(), null);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        assertThat(response.getBody()).containsEntry("scanId", 100L).containsEntry("findings", 2);
        verify(importService).importReport(argThat(r ->
                r.role() == ScanRole.HEAD && "bbb2222".equals(r.expectedCommitSha())
                        && r.gitIntegrationId() == 3L && r.prNumber() == 5L), any());
    }

    @Test
    void theSameReportAgainIs200AndADifferentOneIs409() throws IOException {
        when(importService.existing(any())).thenReturn(
                Optional.of(new ScanImportResult(ScanImportResult.Outcome.DUPLICATE, 100L, 2)));
        assertThat(upload(42L, SECRET, "base", trivy(), null).getStatusCode()).isEqualTo(HttpStatus.OK);

        when(importService.existing(any())).thenReturn(
                Optional.of(new ScanImportResult(ScanImportResult.Outcome.CONFLICT, null, 0)));
        assertThat(upload(42L, SECRET, "base", trivy(), null).getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        verify(importService, never()).importReport(any(), any());
    }

    @Test
    void aTerminalRunIs409() throws IOException {
        run.setStatus(PrWorkflowRunStatus.FAILED);

        assertThat(upload(42L, SECRET, "base", trivy(), null).getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        verify(importService, never()).importReport(any(), any());
    }

    @Test
    void aBodyOverTheLimitIs413() throws IOException {
        byte[] big = new byte[(int) CveReportIntakeService.DEFAULT_MAX_REPORT_BYTES + 1];

        assertThat(upload(42L, SECRET, "base", big, null).getStatusCode()).isEqualTo(HttpStatus.CONTENT_TOO_LARGE);
        verify(importService, never()).importReport(any(), any());
    }

    @Test
    void anUnknownRoleOrAnUnreadableReportIs400() throws IOException {
        assertThat(upload(42L, SECRET, "middle", trivy(), null).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(upload(42L, SECRET, null, trivy(), null).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(upload(42L, SECRET, "base", "<xml/>".getBytes(StandardCharsets.UTF_8), null).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
    }

    @Test
    void aRunOfAnotherWorkflowIs400() throws IOException {
        run.setWorkflowKey("e2e-test");

        assertThat(upload(42L, SECRET, "base", trivy(), null).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    }

    @Test
    void baseThenHeadWakesTheRunExactlyOnce() throws IOException {
        upload(42L, SECRET, "base", trivy(), null);
        verify(notifier, never()).notifyResult(anyLong(), any());

        upload(42L, SECRET, "head", trivy(), null);
        verify(notifier, times(1)).notifyResult(eq(42L),
                argThat(r -> r.status() == DeploymentStatus.READY));
    }

    @Test
    void headThenBaseWakesTheRunExactlyOnce() throws IOException {
        upload(42L, SECRET, "head", trivy(), null);
        upload(42L, SECRET, "base", trivy(), null);

        verify(notifier, times(1)).notifyResult(eq(42L), any());
    }
}
