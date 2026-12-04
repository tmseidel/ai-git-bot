package org.remus.giteabot.prworkflow.cveimpact;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.remus.giteabot.admin.entity.Bot;
import org.remus.giteabot.event.model.WebhookPayload;
import org.remus.giteabot.prworkflow.config.DeploymentTargetRepository;
import org.remus.giteabot.prworkflow.config.WorkflowParamsValidator;
import org.remus.giteabot.prworkflow.config.WorkflowSelectionService;
import org.remus.giteabot.prworkflow.config.entity.DeploymentTarget;
import org.remus.giteabot.prworkflow.config.entity.WorkflowConfiguration;
import org.remus.giteabot.prworkflow.cveimpact.model.FormalDecisionMode;
import org.remus.giteabot.prworkflow.deployment.model.DeploymentStrategyType;
import org.remus.giteabot.prworkflow.model.PrWorkflowCategory;
import org.remus.giteabot.prworkflow.model.PrWorkflowContext;
import org.remus.giteabot.prworkflow.model.WorkflowParamField;
import org.remus.giteabot.prworkflow.model.WorkflowResult;
import org.remus.giteabot.prworkflow.model.WorkflowResultStatus;
import org.remus.giteabot.security.model.VulnerabilitySeverity;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class CveImpactWorkflowTest {

    private final CveImpactServiceFactory factory = mock(CveImpactServiceFactory.class);
    private final WorkflowSelectionService selectionService = mock(WorkflowSelectionService.class);
    private final DeploymentTargetRepository targetRepository = mock(DeploymentTargetRepository.class);
    private final CveImpactWorkflow workflow = new CveImpactWorkflow(factory, selectionService, targetRepository);

    private static DeploymentTarget target(String name, DeploymentStrategyType type) {
        DeploymentTarget target = new DeploymentTarget();
        target.setName(name);
        target.setStrategyType(type);
        return target;
    }

    @Test
    void isAnOptInSecurityWorkflowThatDoesNotHoldTheAiSlot() {
        assertThat(workflow.key()).isEqualTo("cve-impact");
        assertThat(workflow.category()).isEqualTo(PrWorkflowCategory.SECURITY);
        assertThat(workflow.holdsAiPermitForWholeRun()).isFalse();
        WorkflowParamField target = workflow.paramsSchema().require("cveReportTarget");
        assertThat(target.type()).isEqualTo(WorkflowParamField.ParamType.DEPLOYMENT_TARGET);
        assertThat(target.required()).isTrue();
        assertThat(target.targetStrategyType()).isEqualTo(DeploymentStrategyType.CI_ACTION_CVE_REPORT);
    }

    @Test
    void validateParamsRejectsMissingUnknownAndMistypedTargets() {
        when(targetRepository.findByName("scan")).thenReturn(Optional.of(target("scan",
                DeploymentStrategyType.CI_ACTION_CVE_REPORT)));
        when(targetRepository.findByName("preview")).thenReturn(Optional.of(target("preview",
                DeploymentStrategyType.CI_ACTION)));
        when(targetRepository.findByName("gone")).thenReturn(Optional.empty());

        assertThat(workflow.validateParams(Map.of("cveReportTarget", "scan"))).isEmpty();
        assertThat(workflow.validateParams(Map.of())).singleElement().satisfies(e -> assertThat(e).contains("required"));
        assertThat(workflow.validateParams(Map.of("cveReportTarget", "gone"))).singleElement()
                .satisfies(e -> assertThat(e).contains("does not exist"));
        assertThat(workflow.validateParams(Map.of("cveReportTarget", "preview"))).singleElement()
                .satisfies(e -> assertThat(e).contains("CI_ACTION_CVE_REPORT"));
    }

    @Test
    void theParamsValidatorRefusesATargetOfAnotherType() {
        when(targetRepository.findByName("preview")).thenReturn(Optional.of(target("preview",
                DeploymentStrategyType.CI_ACTION)));
        WorkflowParamsValidator validator = new WorkflowParamsValidator(targetRepository);
        Map<String, String> raw = new HashMap<>();
        raw.put("cveReportTarget", "preview");

        assertThatThrownBy(() -> validator.validate(raw, workflow.paramsSchema()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("CI_ACTION_CVE_REPORT");
    }

    @Test
    void runPassesResolvedParamsToTheService() {
        Bot bot = new Bot();
        WorkflowConfiguration configuration = new WorkflowConfiguration();
        configuration.setId(9L);
        bot.setWorkflowConfiguration(configuration);
        when(selectionService.resolveParams(9L, "cve-impact")).thenReturn(Map.of(
                "cveReportTarget", "scan", "minSeverity", "high", "commentWhenUnaffected", true,
                "maxAiFindings", 900L, "maxToolRounds", 0L, "formalDecision", "request-changes-on-affected",
                "decisionMinSeverity", "critical"));
        CveImpactService service = mock(CveImpactService.class);
        when(factory.create(bot)).thenReturn(service);
        when(service.run(any())).thenReturn(CveImpactService.Result.skipped("docs only"));

        WorkflowResult result = workflow.run(new PrWorkflowContext(bot, new WebhookPayload(), 1L, (n, l) -> { },
                () -> false));

        assertThat(result.status()).isEqualTo(WorkflowResultStatus.SKIPPED);
        ArgumentCaptor<CveImpactService.Request> request = ArgumentCaptor.forClass(CveImpactService.Request.class);
        verify(service).run(request.capture());
        assertThat(request.getValue().targetName()).isEqualTo("scan");
        assertThat(request.getValue().minSeverity()).isEqualTo(VulnerabilitySeverity.HIGH);
        assertThat(request.getValue().commentWhenUnaffected()).isTrue();
        assertThat(request.getValue().skipGlobs().matches("docs/readme.md")).isTrue();
        assertThat(request.getValue().maxAiFindings()).isEqualTo(500);
        assertThat(request.getValue().maxToolRounds()).isEqualTo(1);
        assertThat(request.getValue().decisionMode()).isEqualTo(FormalDecisionMode.REQUEST_CHANGES_ON_AFFECTED);
        assertThat(request.getValue().decisionMinSeverity()).isEqualTo(VulnerabilitySeverity.CRITICAL);
    }

    @Test
    void theAiStepRunsWithDefaultLimitsAndAtLeastOneFinding() {
        Bot bot = new Bot();
        WorkflowConfiguration configuration = new WorkflowConfiguration();
        configuration.setId(9L);
        bot.setWorkflowConfiguration(configuration);
        when(selectionService.resolveParams(9L, "cve-impact")).thenReturn(Map.of("cveReportTarget", "scan"));
        assertThat(workflow.paramsSchema().fields()).extracting(WorkflowParamField::name)
                .doesNotContain("aiReachability");
        CveImpactService service = mock(CveImpactService.class);
        when(factory.create(bot)).thenReturn(service);
        when(service.run(any())).thenReturn(CveImpactService.Result.skipped("docs only"));

        workflow.run(new PrWorkflowContext(bot, new WebhookPayload(), 1L, (n, l) -> { }, () -> false));

        ArgumentCaptor<CveImpactService.Request> request = ArgumentCaptor.forClass(CveImpactService.Request.class);
        verify(service).run(request.capture());
        assertThat(request.getValue().maxAiFindings()).isEqualTo(100);
        assertThat(request.getValue().maxToolRounds()).isEqualTo(12);
        assertThat(request.getValue().decisionMode()).isEqualTo(FormalDecisionMode.NONE);
        assertThat(request.getValue().decisionMinSeverity()).isEqualTo(VulnerabilitySeverity.HIGH);
    }

    @Test
    void maxAiFindingsZeroIsRaisedToOne() {
        Bot bot = new Bot();
        WorkflowConfiguration configuration = new WorkflowConfiguration();
        configuration.setId(9L);
        bot.setWorkflowConfiguration(configuration);
        when(selectionService.resolveParams(9L, "cve-impact")).thenReturn(Map.of("cveReportTarget", "scan",
                "maxAiFindings", 0L));
        CveImpactService service = mock(CveImpactService.class);
        when(factory.create(bot)).thenReturn(service);
        when(service.run(any())).thenReturn(CveImpactService.Result.skipped("docs only"));

        workflow.run(new PrWorkflowContext(bot, new WebhookPayload(), 1L, (n, l) -> { }, () -> false));

        ArgumentCaptor<CveImpactService.Request> request = ArgumentCaptor.forClass(CveImpactService.Request.class);
        verify(service).run(request.capture());
        assertThat(request.getValue().maxAiFindings()).isEqualTo(1);
    }
}
