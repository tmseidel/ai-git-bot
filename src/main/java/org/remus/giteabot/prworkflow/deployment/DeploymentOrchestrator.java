package org.remus.giteabot.prworkflow.deployment;

import lombok.extern.slf4j.Slf4j;
import org.remus.giteabot.admin.entity.Bot;
import org.remus.giteabot.event.model.WebhookPayload;
import org.remus.giteabot.prworkflow.PrWorkflowRunService;
import org.remus.giteabot.prworkflow.config.DeploymentTargetService;
import org.remus.giteabot.prworkflow.config.entity.DeploymentTarget;
import org.remus.giteabot.prworkflow.deployment.model.DeploymentRequest;
import org.remus.giteabot.prworkflow.deployment.model.DeploymentResult;
import org.remus.giteabot.prworkflow.deployment.model.DeploymentRevisions;
import org.remus.giteabot.prworkflow.deployment.model.DeploymentStatus;
import org.remus.giteabot.prworkflow.entity.PrWorkflowRun;
import org.remus.giteabot.prworkflow.model.PrWorkflowContext;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * High-level entry point used by workflows that need a per-PR preview
 * deployment. Looks up the bot's configured {@link DeploymentTarget},
 * dispatches to the matching {@link DeploymentStrategy} and — for strategies
 * that {@linkplain DeploymentStrategy#awaitsCallback() await a callback} —
 * blocks until the inbound HTTP callback wakes
 * {@link DeploymentCallbackNotifier}.
 *
 * <p>Typical usage from a workflow (M4+):</p>
 * <pre>{@code
 * DeploymentResult deployment = deploymentOrchestrator.requestDeployment(context);
 * if (deployment.status() != DeploymentStatus.READY) {
 *     return WorkflowResult.failed(...);
 * }
 * String previewUrl = deployment.previewUrl();
 * }</pre>
 */
@Slf4j
@Service
public class DeploymentOrchestrator {

    private final DeploymentStrategyRegistry strategyRegistry;
    private final DeploymentCallbackNotifier callbackNotifier;
    private final PrWorkflowRunService runService;
    private final DeploymentTargetService deploymentTargetService;
    private final String callbackBaseUrl;

    public DeploymentOrchestrator(DeploymentStrategyRegistry strategyRegistry,
                                  DeploymentCallbackNotifier callbackNotifier,
                                  PrWorkflowRunService runService,
                                  DeploymentTargetService deploymentTargetService,
                                  @Value("${app.public-url:http://localhost:8080}") String callbackBaseUrl) {
        this.strategyRegistry = strategyRegistry;
        this.callbackNotifier = callbackNotifier;
        this.runService = runService;
        this.deploymentTargetService = deploymentTargetService;
        this.callbackBaseUrl = callbackBaseUrl == null ? "" : callbackBaseUrl.replaceAll("/+$", "");
    }

    /**
     * Requests a deployment for the PR the workflow context is running on.
     * Returns {@link DeploymentResult#rejected(String)} when the bot has no
     * deployment target configured or the strategy refuses the request.
     */
    public DeploymentResult requestDeployment(PrWorkflowContext context) {
        Bot bot = context.bot();
        DeploymentTarget assigned = bot.getDeploymentTarget();
        if (assigned == null) {
            return DeploymentResult.rejected(
                    "Bot '" + bot.getName() + "' has no deployment target configured");
        }
        return requestDeployment(context, assigned, revisionsFromPayload(context.payload()));
    }

    /**
     * Requests a deployment on an explicitly chosen target instead of the bot's own one — a
     * workflow that configures its target in its parameters (e.g. {@code cve-impact}) runs next to
     * workflows using the bot's target. Head and base come from the webhook payload.
     */
    public DeploymentResult requestDeployment(PrWorkflowContext context, DeploymentTarget target) {
        return requestDeployment(context, target, revisionsFromPayload(context.payload()));
    }

    /**
     * Requests a deployment on {@code target}, pinned to the given commits.
     *
     * @param target    the target to dispatch to; re-read by id so its config is decrypted
     * @param revisions head/base commits and branches; {@code null} values fall back to the payload
     */
    public DeploymentResult requestDeployment(PrWorkflowContext context, DeploymentTarget target,
                                              DeploymentRevisions revisions) {
        if (target == null || target.getId() == null) {
            return DeploymentResult.rejected("No deployment target given");
        }
        // Re-fetch through the service so configJson is decrypted AND the
        // returned entity is detached from the persistence context — the
        // strategy must operate on plaintext, and we must never let a stray
        // flush write the cleartext back to the database.
        DeploymentTarget resolved = deploymentTargetService.findById(target.getId()).orElse(null);
        if (resolved == null) {
            return DeploymentResult.rejected(
                    "Deployment target id=" + target.getId() + " no longer exists");
        }
        target = resolved;
        DeploymentStrategy strategy = strategyRegistry.find(target.getStrategyType()).orElse(null);
        if (strategy == null) {
            return DeploymentResult.rejected("No deployment strategy registered for type "
                    + target.getStrategyType());
        }
        PrWorkflowRun run = runService.getById(context.runId());
        WebhookPayload payload = context.payload();
        long prNumber = payload.getPullRequest() == null ? run.getPrNumber()
                : payload.getPullRequest().getNumber();
        DeploymentRevisions fromPayload = revisionsFromPayload(payload);
        DeploymentRevisions pinned = revisions == null ? fromPayload : revisions;

        DeploymentRequest request = new DeploymentRequest(
                run, target,
                run.getRepoOwner(), run.getRepoName(),
                prNumber,
                firstNonNull(pinned.headSha(), fromPayload.headSha()),
                firstNonNull(pinned.headRef(), fromPayload.headRef()),
                buildCallbackUrl(run),
                firstNonNull(pinned.baseSha(), fromPayload.baseSha()),
                firstNonNull(pinned.baseRef(), fromPayload.baseRef()),
                pinned.defaultBranch(),
                buildReportUploadUrl(run));

        DeploymentResult triggered = strategy.trigger(request);

        if (triggered.status() == DeploymentStatus.READY) {
            // Synchronous success: record the preview URL but keep the run in
            // RUNNING — never flip through WAITING_DEPLOY for an instant.
            runService.setPreviewUrl(run.getId(), triggered.previewUrl());
            return triggered;
        }
        if (triggered.status() != DeploymentStatus.PENDING) {
            // FAILED / REJECTED — surface to the workflow without persisting
            // WAITING_DEPLOY (the run stays RUNNING and the workflow will
            // complete it with the appropriate failure status).
            return triggered;
        }

        // PENDING — persist the handle and the WAITING_DEPLOY transition
        // before we start awaiting the inbound callback.
        runService.markWaitingDeploy(run.getId(), triggered.handleJson());

        if (!strategy.awaitsCallback()) {
            return triggered;
        }

        long timeoutMillis = Math.max(1_000L, target.getTimeoutSeconds() * 1000L);
        try {
            DeploymentCallbackNotifier.CallbackResult callback =
                    callbackNotifier.awaitResult(run.getId(), timeoutMillis);
            if (callback == null) {
                return DeploymentResult.failed(
                        "Timed out after " + target.getTimeoutSeconds() + "s waiting for deployment callback",
                        triggered.handleJson());
            }
            if (callback.status() == DeploymentStatus.READY) {
                runService.resumeFromDeploy(run.getId(), callback.previewUrl());
                return DeploymentResult.ready(callback.previewUrl(), triggered.handleJson());
            }
            return new DeploymentResult(callback.status(), callback.previewUrl(),
                    triggered.handleJson(), callback.errorMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return DeploymentResult.failed("Interrupted while awaiting deployment callback",
                    triggered.handleJson());
        }
    }

    private String buildCallbackUrl(PrWorkflowRun run) {
        return callbackBaseUrl + "/api/workflow-callback/" + run.getId() + "/" + run.getCallbackSecret();
    }

    private String buildReportUploadUrl(PrWorkflowRun run) {
        return callbackBaseUrl + "/api/workflow-report/" + run.getId() + "/" + run.getCallbackSecret();
    }

    private static DeploymentRevisions revisionsFromPayload(WebhookPayload payload) {
        WebhookPayload.PullRequest pr = payload == null ? null : payload.getPullRequest();
        WebhookPayload.Head head = pr == null ? null : pr.getHead();
        WebhookPayload.Head base = pr == null ? null : pr.getBase();
        return new DeploymentRevisions(
                head == null ? null : head.getRef(),
                head == null ? null : head.getSha(),
                base == null ? null : base.getRef(),
                base == null ? null : base.getSha(),
                null);
    }

    private static String firstNonNull(String preferred, String fallback) {
        return preferred != null ? preferred : fallback;
    }
}
