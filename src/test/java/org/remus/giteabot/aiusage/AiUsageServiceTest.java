package org.remus.giteabot.aiusage;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.remus.giteabot.ai.AiAuditContext;
import org.remus.giteabot.ai.AuditRun;
import org.remus.giteabot.ai.model.AuditTrigger;
import org.remus.giteabot.ai.model.StopReason;
import org.remus.giteabot.ai.model.TriggerKind;
import org.remus.giteabot.aiusage.entity.AiInteraction;
import org.remus.giteabot.aiusage.entity.AiToolCall;
import org.remus.giteabot.config.AiUsageProperties;
import org.remus.giteabot.workflowrun.WorkflowRunCancellationService;
import org.remus.giteabot.workflowrun.WorkflowRunRepository;
import org.remus.giteabot.workflowrun.entity.WorkflowRun;
import org.remus.giteabot.workflowrun.model.RunStatus;

import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class AiUsageServiceTest {

    @Mock
    private AiInteractionRepository interactionRepository;

    @Mock
    private AiToolCallRepository toolCallRepository;

    @Mock
    private WorkflowRunRepository runRepository;

    @Mock
    private AiUsageProperties usageProperties;

    private AiUsageService service;

    private static final AuditTrigger TRIGGER = new AuditTrigger(1L, "bot", "my-openai", "my-gitea",
            "owner", "repo", TriggerKind.ISSUE, 7L);

    private final AtomicLong ids = new AtomicLong(100);

    @BeforeEach
    void setUp() {
        service = new AiUsageService(interactionRepository, toolCallRepository, runRepository,
                new WorkflowRunCancellationService(runRepository, event -> { }), usageProperties);
        when(runRepository.save(any())).thenAnswer(inv -> {
            WorkflowRun run = inv.getArgument(0);
            run.setId(ids.incrementAndGet());
            return run;
        });
        when(interactionRepository.save(any())).thenAnswer(inv -> {
            AiInteraction interaction = inv.getArgument(0);
            interaction.setId(ids.incrementAndGet());
            return interaction;
        });
        // Like JPA's getReferenceById: an entity that only carries its id.
        when(runRepository.getReferenceById(any())).thenAnswer(inv -> {
            WorkflowRun run = new WorkflowRun();
            run.setId(inv.getArgument(0));
            return run;
        });
        when(interactionRepository.getReferenceById(any())).thenAnswer(inv -> {
            AiInteraction interaction = new AiInteraction();
            interaction.setId(inv.getArgument(0));
            return interaction;
        });
    }

    @AfterEach
    void tearDown() {
        AiAuditContext.clear();
    }

    // ------------------------------------------------------------------ recording

    @Test
    void openingARunStoresItFromItsTrigger_andItsAttemptsBelongToIt() {
        AuditTrigger trigger = new AuditTrigger(7L, "reviewer", "my-anthropic", "my-gitea",
                "owner", "repo", TriggerKind.PULL_REQUEST, 42L);
        try (AuditRun run = service.openRun("agentic-review", trigger)) {
            run.beginCall();
            service.attemptStarted("my-anthropic");

            ArgumentCaptor<WorkflowRun> runCaptor = ArgumentCaptor.forClass(WorkflowRun.class);
            verify(runRepository).save(runCaptor.capture());
            WorkflowRun saved = runCaptor.getValue();
            assertEquals("agentic-review", saved.getWorkflowType());
            assertEquals(7L, saved.getBotId());
            assertEquals("reviewer", saved.getBotName());
            assertEquals("my-gitea", saved.getGitIntegrationName());
            assertEquals("owner", saved.getRepoOwner());
            assertEquals(TriggerKind.PULL_REQUEST, saved.getTriggerKind());
            assertEquals(42L, saved.getTriggerNumber());
            assertEquals(RunStatus.RUNNING, saved.getState());

            ArgumentCaptor<AiInteraction> captor = ArgumentCaptor.forClass(AiInteraction.class);
            verify(interactionRepository).save(captor.capture());
            AiInteraction interaction = captor.getValue();
            assertEquals(saved.getId(), interaction.getWorkflowRun().getId());
            assertEquals(1, interaction.getRoundNumber());
            assertEquals(1, interaction.getAttempt());
            assertEquals(RunStatus.RUNNING, interaction.getStatus());
        }
    }

    @Test
    void failedAttemptStoresMessageAndStackTrace() {
        try (AuditRun run = service.openRun("review", TRIGGER)) {
            run.beginCall();
            service.attemptStarted("my-anthropic");
            service.attemptFailed(new IllegalStateException("401 Unauthorized"));

            ArgumentCaptor<String> message = ArgumentCaptor.forClass(String.class);
            ArgumentCaptor<String> stackTrace = ArgumentCaptor.forClass(String.class);
            verify(interactionRepository).finish(any(), eq(RunStatus.ERROR), anyLong(), isNull(),
                    eq(0L), eq(0L), eq(0L), eq(0L), message.capture(), stackTrace.capture(), isNull(), isNull(), isNull());
            assertEquals("401 Unauthorized", message.getValue());
            assertTrue(stackTrace.getValue().contains("IllegalStateException"));
        }
    }

    @Test
    void failureWithoutMessageIsRecordedWithClassName() {
        service.openRun("review", TRIGGER);
        service.attemptStarted("my-anthropic");
        service.attemptFailed(new IllegalStateException());

        ArgumentCaptor<String> message = ArgumentCaptor.forClass(String.class);
        verify(interactionRepository).finish(any(), eq(RunStatus.ERROR), anyLong(), isNull(),
                anyLong(), anyLong(), anyLong(), anyLong(), message.capture(), any(), isNull(), isNull(), isNull());
        assertEquals(IllegalStateException.class.getName(), message.getValue());
    }

    @Test
    void callWithoutAnOpenRunIsNotRecorded() {
        service.attemptStarted("my-openai");
        service.usageReported(1, 2, 0, 0, null, null);
        service.attemptSucceeded(StopReason.END_TURN);

        verifyNoInteractions(runRepository, interactionRepository);
    }

    @Test
    void usageIsStoredWhenTheAttemptEnds() {
        service.openRun("review", TRIGGER);
        service.attemptStarted("my-openai");
        service.usageReported(5, 6, 1, 2, null, null);
        service.attemptSucceeded(StopReason.END_TURN);

        verify(interactionRepository).finish(any(), eq(RunStatus.SUCCEEDED), anyLong(), eq("END_TURN"),
                eq(5L), eq(6L), eq(1L), eq(2L), isNull(), isNull(), isNull(), isNull(), isNull());
    }

    @Test
    void usageReportedOutsideAnAttemptIsIgnored() {
        service.usageReported(5, 6, 0, 0, null, null);

        verifyNoInteractions(interactionRepository, runRepository);
    }

    @Test
    void rawPayloadsAreDroppedWhenCaptureIsDisabled() {
        service.openRun("review", TRIGGER);
        when(usageProperties.isRawPayloadsEnabled()).thenReturn(false);
        service.attemptStarted("x");
        service.usageReported(1, 1, 0, 0, "{\"req\":1}", "{\"res\":1}");
        service.attemptSucceeded(StopReason.END_TURN);

        verify(interactionRepository).finish(any(), any(), anyLong(), any(), anyLong(), anyLong(), anyLong(),
                anyLong(), any(), any(), isNull(), isNull(), isNull());
    }

    @Test
    void rawPayloadsAreTruncatedToMaxLength() {
        service.openRun("review", TRIGGER);
        when(usageProperties.isRawPayloadsEnabled()).thenReturn(true);
        when(usageProperties.getEffectiveMaxRawPayloadLength()).thenReturn(5);
        service.attemptStarted("x");
        service.usageReported(1, 1, 0, 0, "abcdefgh", "xyz");
        service.attemptSucceeded(StopReason.END_TURN);

        verify(interactionRepository).finish(any(), any(), anyLong(), any(), anyLong(), anyLong(), anyLong(),
                anyLong(), any(), any(), eq("abcde"), eq("xyz"), isNull());
    }

    @Test
    void toolCallArgumentsAreStoredWithoutRawPayloadLogging() {
        when(usageProperties.isRawPayloadsEnabled()).thenReturn(false);
        try (AuditRun run = service.openRun("review", TRIGGER)) {
            run.beginCall();
            service.attemptStarted("x");
            service.attemptSucceeded(StopReason.TOOL_USE);

            service.toolCallFinished(run, new AuditRun.ToolCallRecord("github", "get_file_contents", 40,
                    true, null, "{\"path\":\"a\"}"));

            ArgumentCaptor<AiToolCall> captor = ArgumentCaptor.forClass(AiToolCall.class);
            verify(toolCallRepository).save(captor.capture());
            assertEquals("{\"path\":\"a\"}", captor.getValue().getArguments());
        }
    }

    @Test
    void runWithoutAiCallsIsStoredWhenOpened() {
        service.openRun("review", TRIGGER).close();

        verify(runRepository).save(any());
        verify(runRepository).finish(any(), eq(RunStatus.SUCCEEDED), any(), isNull(), eq(false));
        verifyNoInteractions(interactionRepository);
    }

    @Test
    void recordingNeverPropagatesPersistenceFailures() {
        doThrow(new RuntimeException("db down")).when(runRepository).save(any());

        assertDoesNotThrow(() -> {
            service.openRun("review", TRIGGER);
            service.attemptStarted("x");
            service.usageReported(1, 2, 0, 0, null, null);
            service.attemptSucceeded(StopReason.END_TURN);
        });
        verify(interactionRepository, never()).save(any());
        verify(interactionRepository, never()).finish(any(), any(), anyLong(), any(), anyLong(), anyLong(),
                anyLong(), anyLong(), any(), any(), any(), any(), any());
    }

    @Test
    void runWhoseRowCouldNotBeStoredIsNeitherQueuedNorFinished() {
        doThrow(new RuntimeException("db down")).when(runRepository).save(any());

        service.openRun("review", TRIGGER);
        service.runQueued();
        service.runAdmitted();
        AiAuditContext.clear();

        verify(runRepository, never()).queue(any(), any());
        verify(runRepository, never()).admit(any(), any());
        verify(runRepository, never()).finish(any(), any(), any(), any(), anyBoolean());
    }
}
