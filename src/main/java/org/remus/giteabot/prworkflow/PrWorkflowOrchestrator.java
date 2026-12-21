package org.remus.giteabot.prworkflow;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.remus.giteabot.admin.AiIntegrationConcurrencyLimiter;
import org.remus.giteabot.admin.entity.Bot;
import org.remus.giteabot.agent.loop.AgentRunContext;
import org.remus.giteabot.ai.AiRetryContext;
import org.remus.giteabot.ai.AuditRun;
import org.remus.giteabot.aiusage.AiUsageService;
import org.remus.giteabot.audit.PrAuditEventService;
import org.remus.giteabot.audit.entity.PrAuditEvent;
import org.remus.giteabot.audit.model.ActorType;
import org.remus.giteabot.audit.model.AuditEventType;
import org.remus.giteabot.event.model.WebhookEventKind;
import org.remus.giteabot.event.model.WebhookPayload;
import org.remus.giteabot.eventhook.EventHookPublisher;
import org.remus.giteabot.eventhook.model.EventHookEventType;
import org.remus.giteabot.notification.WorkflowRetryNotices;
import org.remus.giteabot.prworkflow.config.WorkflowSelectionService;
import org.remus.giteabot.prworkflow.entity.PrWorkflowRun;
import org.remus.giteabot.prworkflow.entity.PrWorkflowStep;
import org.remus.giteabot.prworkflow.model.PrWorkflowCategory;
import org.remus.giteabot.prworkflow.model.PrWorkflowContext;
import org.remus.giteabot.prworkflow.model.PrWorkflowRunStatus;
import org.remus.giteabot.prworkflow.model.WorkflowResult;
import org.remus.giteabot.prworkflow.model.WorkflowResultStatus;
import org.remus.giteabot.prworkflow.review.ReviewWorkflow;
import org.remus.giteabot.workflowrun.RunCancelledByUserException;
import org.remus.giteabot.workflowrun.WorkflowRunTriggers;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;

@Slf4j
@Service
@RequiredArgsConstructor
public class PrWorkflowOrchestrator {

    private final PrWorkflowRegistry registry;
    private final PrWorkflowRunService runService;
    private final PrWorkflowMetrics metrics;
    private final PrWorkflowRunLockManager lockManager;
    private final WorkflowSelectionService workflowSelectionService;
    private final PrAuditEventService auditService;
    private final EventHookPublisher eventHookPublisher;
    private final WorkflowRetryNotices retryNotices;
    private final AiIntegrationConcurrencyLimiter concurrencyLimiter;
    private final AiUsageService aiUsageService;

    /**
     * Runs every enabled workflow that {@linkplain PrWorkflow#runsOn runs on} {@code trigger}.
     *
     * @param trigger the webhook event that asked for the bot's PR workflows
     */
    public List<PrWorkflowRun> runAll(Bot bot, WebhookPayload payload, WebhookEventKind trigger) {
        if (bot == null) throw new IllegalArgumentException("bot must not be null");
        List<String> workflowKeys = enabledWorkflowKeys(bot, workflowSelectionService);
        if (workflowKeys.isEmpty()) {
            log.debug("[Bot '{}'] No workflows enabled", bot.getName());
            return List.of();
        }
        List<PrWorkflowRun> runs = new ArrayList<>(workflowKeys.size());
        for (String key : workflowKeys) {
            Optional<PrWorkflow> workflow = registry.find(key);
            if (workflow.isEmpty()) {
                log.warn("[Bot '{}'] Skipping unregistered workflow key '{}'", bot.getName(), key);
                continue;
            }
            if (!workflow.get().runsOn(trigger)) {
                log.debug("[Bot '{}'] Workflow '{}' does not run on {}", bot.getName(), key, trigger);
                continue;
            }
            try {
                runs.add(run(bot, payload, key));
            } catch (RuntimeException e) {
                log.error("[Bot '{}'] Workflow '{}' failed: {}", bot.getName(), key, e.getMessage(), e);
            }
        }
        return runs;
    }

    /**
     * Returns the PR workflow keys {@link #runAll} executes for {@code bot}: the enabled keys of
     * its workflow configuration, or just the review workflow when it has none.
     */
    public static List<String> enabledWorkflowKeys(Bot bot, WorkflowSelectionService workflowSelectionService) {
        if (bot.getWorkflowConfiguration() == null) {
            return List.of(ReviewWorkflow.KEY);
        }
        return workflowSelectionService.enabledWorkflowKeys(bot.getWorkflowConfiguration().getId());
    }

    /**
     * Whether {@code workflowKey} is among the {@link #enabledWorkflowKeys enabled PR workflows} of
     * {@code bot}. A failing lookup counts as disabled, so a slash command falls through to the
     * regular comment handling instead of failing the webhook.
     */
    public static boolean isWorkflowEnabled(Bot bot, String workflowKey,
                                            WorkflowSelectionService workflowSelectionService) {
        if (bot == null || workflowKey == null) {
            return false;
        }
        try {
            return enabledWorkflowKeys(bot, workflowSelectionService).contains(workflowKey);
        } catch (RuntimeException e) {
            log.debug("[Bot '{}'] enabled-check for workflow '{}' failed: {}",
                    bot.getName(), workflowKey, e.getMessage());
            return false;
        }
    }

    public PrWorkflowRun run(Bot bot, WebhookPayload payload, String workflowKey) {
        return run(bot, payload, workflowKey, Map.of());
    }

    public PrWorkflowRun run(Bot bot, WebhookPayload payload, String workflowKey,
                             Map<String, String> hints) {
        if (bot == null) throw new IllegalArgumentException("bot must not be null");
        if (payload == null) throw new IllegalArgumentException("payload must not be null");
        PrWorkflow workflow = registry.require(workflowKey);

        String owner = resolveOwner(payload);
        String repoName = resolveRepoName(payload);
        Long prNumber = resolvePrNumber(payload);
        if (owner == null || repoName == null || prNumber == null) {
            throw new IllegalArgumentException("Webhook payload is missing repository/PR identity ("
                    + "owner=" + owner + ", repo=" + repoName + ", pr=" + prNumber + ")");
        }

        // The workflow run (see AiUsageService.openRun) is opened and stored before the integration's slot is
        // taken, so every run is listed and a job waiting behind the limit shows as QUEUED; the PR
        // run row, its audit events and webhooks only start once the slot is granted.
        AuditRun auditRun = aiUsageService.openRun(workflow.key(), WorkflowRunTriggers.of(bot, payload));
        try {
            if (!workflow.holdsAiPermitForWholeRun()) {
                // The workflow takes the slot itself around its AI phase (see PrWorkflow).
                return runWithPermit(bot, payload, workflow, hints, owner, repoName, prNumber, auditRun);
            }
            return concurrencyLimiter.withPermit(bot.getAiIntegration(),
                    () -> runWithPermit(bot, payload, workflow, hints, owner, repoName, prNumber, auditRun));
        } catch (WorkflowCancelledException cancelled) {
            // Interrupted while waiting for the slot (shutdown): the job never started. A run the
            // operator cancelled keeps the CANCELLED state the request already wrote: not a failure.
            if (!(cancelled instanceof RunCancelledByUserException)) {
                auditRun.fail("Cancelled: " + cancelled.getMessage());
            }
            throw cancelled;
        } finally {
            auditRun.close();
        }
    }

    /**
     * The run itself, executed while holding the AI integration's slot — unless the workflow
     * {@linkplain PrWorkflow#holdsAiPermitForWholeRun() takes the slot itself}.
     */
    private PrWorkflowRun runWithPermit(Bot bot, WebhookPayload payload, PrWorkflow workflow,
                                        Map<String, String> hints, String owner, String repoName,
                                        Long prNumber, AuditRun auditRun) {
        PrWorkflowRun run = lockManager.withLock(bot.getId(), owner, repoName, prNumber, workflow.key(),
                () -> runService.start(bot.getId(), owner, repoName, prNumber, workflow.key()));
        log.debug("[Workflow '{}'] Started run id={}", workflow.key(), run.getId());

        auditService.record(PrAuditEvent.builder()
                .eventType(AuditEventType.PR_WORKFLOW_RUN_STARTED)
                .eventTimestamp(run.getStartedAt())
                .botId(bot.getId()).repoOwner(owner).repoName(repoName).prNumber(prNumber)
                .runId(run.getId())
                .actorType(ActorType.SYSTEM.name()).actorId("orchestrator")
                .eventPayloadJson(PrAuditEventService.toJson(Map.of(
                        "workflow_key", workflow.key(), "trigger", "webhook")))
                .build());
        Map<String, Object> startedData = new LinkedHashMap<>();
        startedData.put("workflowKey", workflow.key());
        startedData.put("runId", run.getId());
        startedData.put("trigger", "webhook");
        publishRunEvent(EventHookEventType.PR_WORKFLOW_STARTED, bot, owner, repoName, prNumber, startedData);

        Instant startInstant = run.getStartedAt() == null ? Instant.now() : run.getStartedAt();

        Consumer<AgentRunContext.ToolCallRecord> toolCallConsumer = record ->
            auditService.emitToolCall(bot.getId(), owner, repoName, prNumber, run.getId(),
                    null, null,
                    record.round(), record.toolName(), record.arguments(),
                    record.resultExcerpt(), record.success(),
                    record.durationMs(), record.inputTokens(), record.outputTokens());

        PrWorkflowContext context = new PrWorkflowContext(bot, payload, run.getId(),
                (name, log) -> {
                    PrWorkflowRun r = runService.appendStep(run.getId(), name, "INFO", log);
                    if (!r.getSteps().isEmpty()) {
                        PrWorkflowStep last = r.getSteps().getLast();
                        auditService.record(PrAuditEvent.builder()
                                .eventType(AuditEventType.PR_WORKFLOW_STEP_APPENDED)
                                .botId(bot.getId()).repoOwner(owner).repoName(repoName).prNumber(prNumber)
                                .runId(run.getId())
                                .actorType(ActorType.SYSTEM.name()).actorId("workflow-step")
                                .eventPayloadJson(PrAuditEventService.toJson(Map.of(
                                        "run_id", run.getId(), "step_order", last.getStepOrder())))
                                .stepIndex(last.getStepOrder()).stepName(last.getName()).stepStatus(last.getStatus())
                                .build());
                    }
                },
                () -> !runService.isActive(run.getId()),
                hints == null ? Map.of() : hints,
                toolCallConsumer);

        try {
            retryNotices.installForPullRequest(bot, workflow.key(), owner, repoName, prNumber);
            WorkflowResult result = workflow.run(context);
            if (result == null) {
                throw new IllegalStateException("PrWorkflow '" + workflow.key() + "' returned null");
            }
            PrWorkflowRunStatus desired = mapTerminalStatus(result.status());
            PrWorkflowRun completed = runService.complete(run.getId(), desired, result.summary());
            PrWorkflowRunStatus effective = completed.getStatus() != null ? completed.getStatus() : desired;
            if (effective == PrWorkflowRunStatus.FAILED) {
                auditRun.fail(completed.getSummary());
            }
            metrics.recordRun(workflow.key(), effective, Duration.between(startInstant, Instant.now()));
            auditService.record(PrAuditEvent.builder()
                    .eventType(AuditEventType.PR_WORKFLOW_RUN_COMPLETED)
                    .eventTimestamp(Instant.now())
                    .botId(bot.getId()).repoOwner(owner).repoName(repoName).prNumber(prNumber)
                    .runId(run.getId())
                    .actorType(ActorType.SYSTEM.name()).actorId("orchestrator")
                    .eventPayloadJson(PrAuditEventService.toJson(Map.of(
                            "run_status", effective.name(), "workflow_key", workflow.key(),
                            "summary", completed.getSummary() != null ? completed.getSummary() : "")))
                    .durationMs(Duration.between(startInstant, Instant.now()).toMillis())
                    .build());

            if (workflow.category() == PrWorkflowCategory.REVIEW) {
                auditService.record(PrAuditEvent.builder()
                        .eventType(effective == PrWorkflowRunStatus.SUCCESS ? AuditEventType.REVIEW_COMPLETED: AuditEventType.REVIEW_FAILED)
                        .eventTimestamp(Instant.now())
                        .botId(bot.getId()).repoOwner(owner).repoName(repoName).prNumber(prNumber)
                        .runId(run.getId())
                        .actorType(ActorType.BOT.name()).actorId(bot.getName())
                        .eventPayloadJson(PrAuditEventService.toJson(Map.of("workflow_key", workflow.key())))
                        .build());

                if(effective == PrWorkflowRunStatus.SUCCESS) {
                    auditService.record(PrAuditEvent.builder()
                            .eventType(AuditEventType.FINDING_POSTED)
                            .eventTimestamp(Instant.now())
                            .botId(bot.getId()).repoOwner(owner).repoName(repoName).prNumber(prNumber)
                            .runId(run.getId())
                            .actorType(ActorType.BOT.name()).actorId(bot.getName())
                            .eventPayloadJson(PrAuditEventService.toJson(Map.of(
                                    "workflow_key", workflow.key(),
                                    "note", "v1 proxy: one event per posted review")))
                            .build());
                }
            }

            Map<String, Object> completedData = new LinkedHashMap<>();
            completedData.put("workflowKey", workflow.key());
            completedData.put("runId", completed.getId());
            completedData.put("status", effective.name());
            completedData.put("durationMs", Duration.between(startInstant, Instant.now()).toMillis());
            if (completed.getSummary() != null && !completed.getSummary().isBlank()) {
                completedData.put("summary", completed.getSummary());
            }
            publishRunEvent(effective == PrWorkflowRunStatus.SUCCESS ? EventHookEventType.PR_WORKFLOW_COMPLETED : EventHookEventType.PR_WORKFLOW_FAILED, bot, owner, repoName, prNumber, completedData);
            log.info("[Workflow '{}'] Finished run id={} status={}", workflow.key(), completed.getId(), effective);
            return completed;
        } catch (RunCancelledByUserException cancelled) {
            // The operator stopped this run on the Workflow runs page: the PR run says so instead of
            // looking superseded by a newer one, and nothing is published after the cancellation.
            String summary = truncateForSummary(cancelled.getMessage());
            try {
                runService.appendStep(run.getId(), "cancelled", "INFO", cancelled.getMessage());
                runService.complete(run.getId(), PrWorkflowRunStatus.CANCELLED_BY_USER,
                        "Cancelled by the operator");
            } catch (RuntimeException persistErr) {
                log.warn("Failed to persist the cancellation of run id={}: {}", run.getId(),
                        persistErr.getMessage());
            }
            metrics.recordRun(workflow.key(), PrWorkflowRunStatus.CANCELLED_BY_USER,
                    Duration.between(startInstant, Instant.now()));
            auditService.record(PrAuditEvent.builder()
                    .eventType(AuditEventType.PR_WORKFLOW_RUN_COMPLETED)
                    .eventTimestamp(Instant.now())
                    .botId(bot.getId()).repoOwner(owner).repoName(repoName).prNumber(prNumber)
                    .runId(run.getId())
                    .actorType(ActorType.SYSTEM.name()).actorId("orchestrator")
                    .eventPayloadJson(PrAuditEventService.toJson(Map.of(
                            "run_status", "CANCELLED_BY_USER", "workflow_key", workflow.key(),
                            "reason", summary)))
                    .build());
            log.info("[Workflow '{}'] Run id={} CANCELLED_BY_USER", workflow.key(), run.getId());
            return runService.getById(run.getId());
        } catch (WorkflowCancelledException cancelled) {
            auditRun.fail("Cancelled: " + cancelled.getMessage());
            try {
                runService.appendStep(run.getId(), "cancelled", "INFO", cancelled.getMessage());
                // A superseded run is already CANCELLED (complete() leaves terminal runs alone); a
                // workflow that cancels itself (e.g. the PR head moved, #692) is still RUNNING.
                runService.complete(run.getId(), PrWorkflowRunStatus.CANCELLED,
                        "Cancelled: " + truncateForSummary(cancelled.getMessage()));
            } catch (RuntimeException persistErr) {
                log.warn("Failed to persist the cancellation of run id={}: {}", run.getId(),
                        persistErr.getMessage());
            }
            metrics.recordRun(workflow.key(), PrWorkflowRunStatus.CANCELLED,
                    Duration.between(startInstant, Instant.now()));
            auditService.record(PrAuditEvent.builder()
                    .eventType(AuditEventType.PR_WORKFLOW_RUN_COMPLETED)
                    .eventTimestamp(Instant.now())
                    .botId(bot.getId()).repoOwner(owner).repoName(repoName).prNumber(prNumber)
                    .runId(run.getId())
                    .actorType(ActorType.SYSTEM.name()).actorId("orchestrator")
                    .eventPayloadJson(PrAuditEventService.toJson(Map.of(
                            "run_status", "CANCELLED", "workflow_key", workflow.key(),
                            "reason", cancelled.getMessage())))
                    .build());
            log.info("[Workflow '{}'] Run id={} CANCELLED", workflow.key(), run.getId());
            return runService.getById(run.getId());
        } catch (RuntimeException e) {
            String summary = "Workflow failed: " + truncateForSummary(e.getMessage());
            auditRun.fail(summary);
            try {
                runService.appendStep(run.getId(), "exception", "ERROR", stackTraceSnippet(e));
                runService.complete(run.getId(), PrWorkflowRunStatus.FAILED, summary);
            } catch (RuntimeException persistErr) {
                log.error("Failed to persist FAILED status for run id={}", run.getId(), persistErr);
            }
            metrics.recordRun(workflow.key(), PrWorkflowRunStatus.FAILED,
                    Duration.between(startInstant, Instant.now()));
            auditService.record(PrAuditEvent.builder()
                    .eventType(AuditEventType.PR_WORKFLOW_RUN_COMPLETED)
                    .eventTimestamp(Instant.now())
                    .botId(bot.getId()).repoOwner(owner).repoName(repoName).prNumber(prNumber)
                    .runId(context.runId())
                    .actorType(ActorType.SYSTEM.name()).actorId("orchestrator")
                    .eventPayloadJson(PrAuditEventService.toJson(Map.of(
                            "run_status", "FAILED", "workflow_key", workflow.key(),
                            "error", truncateForSummary(e.getMessage()))))
                    .build());
            Map<String, Object> failedData = new LinkedHashMap<>();
            failedData.put("workflowKey", workflow.key());
            failedData.put("runId", run.getId());
            failedData.put("error", truncateForSummary(e.getMessage()));
            publishRunEvent(EventHookEventType.PR_WORKFLOW_FAILED, bot, owner, repoName, prNumber, failedData);
            log.error("[Workflow '{}'] Run id={} FAILED", workflow.key(), run.getId(), e);
            throw e;
        } finally {
            AiRetryContext.clear();
        }
    }

    /**
     * Publishes an outgoing-webhook event for a workflow run (run id travels in
     * {@code data}; the envelope's issue slot stays null). Delivery is
     * fire-and-forget from this class's perspective — the publisher persists
     * PENDING rows and never throws, so webhook delivery can never affect the run.
     */
    private void publishRunEvent(EventHookEventType type, Bot bot, String owner, String repoName,
                                 Long prNumber, Map<String, Object> data) {
        eventHookPublisher.publish(type, bot, owner, repoName, prNumber, null, data);
    }

    private PrWorkflowRunStatus mapTerminalStatus(WorkflowResultStatus status) {
        return switch (status) {
            case SUCCESS, SKIPPED -> PrWorkflowRunStatus.SUCCESS;
            case FAILED -> PrWorkflowRunStatus.FAILED;
        };
    }

    private String stackTraceSnippet(Throwable t) {
        StringBuilder sb = new StringBuilder();
        sb.append(t.getClass().getName()).append(": ").append(t.getMessage()).append('\n');
        StackTraceElement[] trace = t.getStackTrace();
        int limit = Math.min(20, trace.length);
        for (int i = 0; i < limit; i++) sb.append("\tat ").append(trace[i]).append('\n');
        return sb.toString();
    }

    private String truncateForSummary(String value) {
        if (value == null) return "(no message)";
        return value.length() > 256 ? value.substring(0, 253) + "..." : value;
    }

    private String resolveOwner(WebhookPayload payload) {
        if (payload.getRepository() != null && payload.getRepository().getOwner() != null)
            return payload.getRepository().getOwner().getLogin();
        return null;
    }

    private String resolveRepoName(WebhookPayload payload) {
        if (payload.getRepository() != null) return payload.getRepository().getName();
        return null;
    }

    private Long resolvePrNumber(WebhookPayload payload) {
        if (payload.getPullRequest() != null && payload.getPullRequest().getNumber() != null)
            return payload.getPullRequest().getNumber();
        if (payload.getIssue() != null && payload.getIssue().getNumber() != null
                && payload.getIssue().getPullRequest() != null)
            return payload.getIssue().getNumber();
        if (payload.getNumber() != null) return payload.getNumber();
        return null;
    }
}
