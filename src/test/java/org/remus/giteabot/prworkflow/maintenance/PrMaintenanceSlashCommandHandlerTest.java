package org.remus.giteabot.prworkflow.maintenance;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.remus.giteabot.admin.RepositoryPlatformFactory;
import org.remus.giteabot.admin.entity.Bot;
import org.remus.giteabot.event.model.WebhookPayload;
import org.remus.giteabot.notification.CommentAcknowledgement;
import org.remus.giteabot.prworkflow.PrWorkflowOrchestrator;
import org.remus.giteabot.prworkflow.config.WorkflowSelectionService;
import org.remus.giteabot.prworkflow.config.entity.WorkflowConfiguration;
import org.remus.giteabot.repository.RepositoryApiClient;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.remus.giteabot.event.WebhookPayloads.commentPayload;

class PrMaintenanceSlashCommandHandlerTest {

    private PrWorkflowOrchestrator orchestrator;
    private WorkflowSelectionService selectionService;
    private PrMaintenanceSlashCommandHandler handler;
    private Bot bot;

    @BeforeEach
    void setUp() {
        orchestrator = mock(PrWorkflowOrchestrator.class);
        selectionService = mock(WorkflowSelectionService.class);
        RepositoryPlatformFactory repositoryPlatformFactory = mock(RepositoryPlatformFactory.class);
        when(repositoryPlatformFactory.getApiClient(any())).thenReturn(mock(RepositoryApiClient.class));
        handler = new PrMaintenanceSlashCommandHandler(orchestrator, selectionService, repositoryPlatformFactory,
                new CommentAcknowledgement(repositoryPlatformFactory));
        WorkflowConfiguration configuration = new WorkflowConfiguration();
        configuration.setId(7L);
        bot = new Bot();
        bot.setName("ai-bot");
        bot.setWorkflowConfiguration(configuration);
        when(selectionService.enabledWorkflowKeys(7L)).thenReturn(List.of("review", PrMaintenanceWorkflow.KEY));
    }

    @Test
    void resolveConflictsDispatchesTheWorkflow() {
        WebhookPayload payload = commentPayload("@ai-bot resolve-conflicts");

        assertThat(handler.tryHandle(bot, payload)).isTrue();

        verify(orchestrator).run(eq(bot), eq(payload), eq(PrMaintenanceWorkflow.KEY), eq(Map.of()));
    }

    @Test
    void otherCommentsAreNotTheCommand() {
        for (String body : List.of("@ai-bot please resolve conflicts", "@ai-bot resolve-conflicts-later",
                "resolve-conflicts", "@ai-bot review again")) {
            WebhookPayload payload = commentPayload(body);
            assertThat(handler.tryHandle(bot, payload)).as(body).isFalse();
        }
        verify(orchestrator, never()).run(any(), any(), any(), any());
    }

    @Test
    void fixWithFindingReferencesDispatchesTheWorkflowWithTheReferencesAsHint() {
        WebhookPayload payload = commentPayload("@ai-bot fix O12-F3");

        assertThat(handler.tryHandle(bot, payload)).isTrue();

        verify(orchestrator).run(eq(bot), eq(payload), eq(PrMaintenanceWorkflow.KEY),
                eq(Map.of(PrMaintenanceWorkflow.HINT_FINDINGS, "O12-F3")));
    }

    @Test
    void fixAcceptsSeveralReferencesSeparatedBySpacesOrCommasNormalisedAndDeduplicated() {
        WebhookPayload payload = commentPayload("Thanks!\n@ai-bot fix o12-f3, O12-F5  O12-F3 O7\nCheers");

        assertThat(handler.tryHandle(bot, payload)).isTrue();

        verify(orchestrator).run(eq(bot), eq(payload), eq(PrMaintenanceWorkflow.KEY),
                eq(Map.of(PrMaintenanceWorkflow.HINT_FINDINGS, "O12-F3 O12-F5 O7")));
    }

    @Test
    void fixWithReviewOrAssessmentReferencesIsStillTheCommandSoTheRunCanRefuseThem() {
        for (String body : List.of("@ai-bot fix O12", "@ai-bot fix O12-A")) {
            assertThat(handler.tryHandle(bot, commentPayload(body))).as(body).isTrue();
        }
    }

    @Test
    void fixWithoutAStrictReferenceListIsNotTheCommand() {
        for (String body : List.of("@ai-bot fix the typo", "@ai-bot fix O12-F3 please", "@ai-bot fix",
                "@ai-bot fix O12-F3x", "@ai-bot fixO12-F3", "@ai-bot fix-it O12-F3", "fix O12-F3",
                "@ai-bot please fix O12-F3")) {
            assertThat(handler.tryHandle(bot, commentPayload(body))).as(body).isFalse();
        }
        verify(orchestrator, never()).run(any(), any(), any(), any());
    }

    @Test
    void aBotWithoutTheWorkflowDoesNotClaimTheCommand() {
        when(selectionService.enabledWorkflowKeys(7L)).thenReturn(List.of("review"));
        WebhookPayload payload = commentPayload("@ai-bot resolve-conflicts");

        assertThat(handler.tryHandle(bot, payload)).isFalse();
    }
}
