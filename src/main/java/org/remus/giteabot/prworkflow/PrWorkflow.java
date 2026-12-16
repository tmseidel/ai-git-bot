package org.remus.giteabot.prworkflow;

import org.remus.giteabot.event.model.WebhookEventKind;
import org.remus.giteabot.prworkflow.model.PrWorkflowCategory;
import org.remus.giteabot.prworkflow.model.PrWorkflowContext;
import org.remus.giteabot.prworkflow.model.WorkflowResult;

/**
 * Strategy contract for one pluggable follow-up workflow that runs on a pull
 * request after a webhook event.
 *
 * <p>This is the central SPI of milestone M1. Implementations are registered
 * automatically through Spring DI and discovered by
 * {@link PrWorkflowRegistry}. The legacy PR-review path is the first
 * implementation ({@code org.remus.giteabot.prworkflow.review.ReviewWorkflow})
 * and continues to be enabled by default for every bot.</p>
 *
 * <p>Implementations must be idempotent and safe to call multiple times for
 * the same PR — the orchestrator already deduplicates concurrent in-flight
 * runs for the same {@code (bot, repo, prNumber, workflowKey)} tuple, but
 * workflows may still be retried after transient failures.</p>
 */
public interface PrWorkflow extends WorkflowDescriptor {

    /**
     * Coarse category for grouping in UI and for default-enable decisions.
     */
    PrWorkflowCategory category();

    /**
     * Executes the workflow for the given context. Must not throw checked
     * exceptions; runtime exceptions are caught by
     * {@link PrWorkflowOrchestrator} and recorded as a {@code FAILED} run.
     *
     * @param context immutable run context, never {@code null}
     * @return a non-{@code null} {@link WorkflowResult}; never {@code null}
     */
    WorkflowResult run(PrWorkflowContext context);

    /**
     * Whether {@link PrWorkflowOrchestrator} holds the bot's AI-integration concurrency slot for
     * the whole run ({@code true}, the default). A workflow that spends most of its time waiting
     * for something else — e.g. a CI job — returns {@code false} and takes the slot itself, only
     * around its AI calls ({@code AiIntegrationConcurrencyLimiter#withPermit}), so it never blocks
     * the bot's other workflows while it waits.
     */
    default boolean holdsAiPermitForWholeRun() {
        return true;
    }

    /**
     * Whether {@link PrWorkflowOrchestrator#runAll} starts this workflow for an automatic trigger —
     * the webhook event that asked for the bot's PR workflows (opened, synchronized, reviewer added,
     * assigned, or a "review again" comment). Every trigger by default; a workflow that should only
     * run on some of them (e.g. on assignment) overrides it. Slash commands run their workflow
     * directly ({@link PrWorkflowOrchestrator#run}) and are not filtered by this.
     */
    default boolean runsOn(WebhookEventKind trigger) {
        return true;
    }
}

