package org.remus.giteabot.prworkflow.maintenance;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;
import org.remus.giteabot.admin.entity.Bot;
import org.remus.giteabot.event.model.WebhookEventKind;
import org.remus.giteabot.event.model.WebhookPayload;
import org.remus.giteabot.prworkflow.config.WorkflowSelectionService;
import org.remus.giteabot.prworkflow.config.entity.WorkflowConfiguration;
import org.remus.giteabot.prworkflow.model.PrWorkflowContext;
import org.remus.giteabot.prworkflow.model.WorkflowParamField;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PrMaintenanceWorkflowTest {

    private final PrMaintenanceServiceFactory factory = mock(PrMaintenanceServiceFactory.class);
    private final WorkflowSelectionService selection = mock(WorkflowSelectionService.class);
    private final PrMaintenanceWorkflow workflow = new PrMaintenanceWorkflow(factory, selection);

    @ParameterizedTest
    @EnumSource(WebhookEventKind.class)
    void runsAutomaticallyOnlyWhenTheBotIsAssigned(WebhookEventKind trigger) {
        assertThat(workflow.runsOn(trigger)).isEqualTo(trigger == WebhookEventKind.PR_ASSIGNED);
    }

    @Test
    void maxConflictedFilesIsAnIntegerOfAtLeastOne() {
        WorkflowParamField field = workflow.paramsSchema().fields().getFirst();

        assertThat(field.name()).isEqualTo(PrMaintenanceParam.MAX_CONFLICTED_FILES.key());
        assertThat(field.type()).isEqualTo(WorkflowParamField.ParamType.INTEGER);
        assertThat(field.minimum()).isEqualTo(1L);
        assertThat(field.defaultValue()).isEqualTo(String.valueOf(PrMaintenanceWorkflow.DEFAULT_MAX_CONFLICTED_FILES));
    }

    @Test
    void passesTheConfiguredLimitToTheServiceAndNeverLessThanOne() {
        WorkflowConfiguration configuration = new WorkflowConfiguration();
        configuration.setId(3L);
        Bot bot = new Bot();
        bot.setWorkflowConfiguration(configuration);
        PrMaintenanceService service = mock(PrMaintenanceService.class);
        when(factory.create(bot)).thenReturn(service);
        when(service.run(any())).thenReturn(PrMaintenanceService.Result.success("ok"));
        PrWorkflowContext context = new PrWorkflowContext(bot, new WebhookPayload(), 1L, (n, l) -> { }, () -> false);

        when(selection.resolveParams(3L, PrMaintenanceWorkflow.KEY)).thenReturn(Map.of("maxConflictedFiles", 5));
        workflow.run(context);
        when(selection.resolveParams(3L, PrMaintenanceWorkflow.KEY)).thenReturn(Map.of("maxConflictedFiles", 0));
        workflow.run(context);

        ArgumentCaptor<PrMaintenanceService.Request> request = ArgumentCaptor.forClass(PrMaintenanceService.Request.class);
        verify(service, times(2)).run(request.capture());
        assertThat(request.getAllValues()).extracting(PrMaintenanceService.Request::maxConflictedFiles)
                .containsExactly(5, 1);
    }

    @Test
    void maxFindingsPerFixIsAnIntegerFromOneToTwenty() {
        WorkflowParamField field = workflow.paramsSchema().fields().get(1);

        assertThat(field.name()).isEqualTo(PrMaintenanceParam.MAX_FINDINGS_PER_FIX.key());
        assertThat(field.type()).isEqualTo(WorkflowParamField.ParamType.INTEGER);
        assertThat(field.minimum()).isEqualTo(1L);
        assertThat(field.maximum()).isEqualTo(20L);
        assertThat(field.defaultValue()).isEqualTo("5");
    }

    @Test
    void theFixHintRunsTheFindingFixWithTheReferencesAndTheClampedLimit() {
        WorkflowConfiguration configuration = new WorkflowConfiguration();
        configuration.setId(3L);
        Bot bot = new Bot();
        bot.setWorkflowConfiguration(configuration);
        FindingFixService fix = mock(FindingFixService.class);
        when(factory.createFindingFix(bot)).thenReturn(fix);
        when(fix.run(any())).thenReturn(PrMaintenanceService.Result.success("ok"));
        PrWorkflowContext context = new PrWorkflowContext(bot, new WebhookPayload(), 1L, (n, l) -> { }, () -> false,
                Map.of(PrMaintenanceWorkflow.HINT_FINDINGS, "O12-F3 O12-F5"));

        when(selection.resolveParams(3L, PrMaintenanceWorkflow.KEY)).thenReturn(Map.of("maxFindingsPerFix", 2));
        workflow.run(context);
        when(selection.resolveParams(3L, PrMaintenanceWorkflow.KEY)).thenReturn(Map.of("maxFindingsPerFix", 0));
        workflow.run(context);

        ArgumentCaptor<FindingFixService.Request> request = ArgumentCaptor.forClass(FindingFixService.Request.class);
        verify(fix, times(2)).run(request.capture());
        assertThat(request.getAllValues()).extracting(FindingFixService.Request::maxFindings).containsExactly(2, 1);
        assertThat(request.getValue().references()).containsExactly("O12-F3", "O12-F5");
        verify(factory, never()).create(any());
    }
}
