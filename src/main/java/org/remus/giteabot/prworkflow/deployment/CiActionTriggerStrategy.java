package org.remus.giteabot.prworkflow.deployment;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.remus.giteabot.prworkflow.deployment.model.DeploymentRequest;
import org.remus.giteabot.prworkflow.deployment.model.DeploymentResult;
import org.remus.giteabot.prworkflow.deployment.model.DeploymentStrategyType;
import org.remus.giteabot.prworkflow.entity.PrWorkflowRun;
import org.remus.giteabot.repository.RepositoryApiClient;
import org.remus.giteabot.repository.model.RepositoryType;
import org.remus.giteabot.util.JsonNodes;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.Optional;

/**
 * M6 — Deployment strategy that triggers the Git provider's <em>native</em>
 * CI (GitHub Actions, Gitea Actions ≥ 1.21, GitLab CI, Bitbucket Pipelines)
 * via the {@link RepositoryApiClient} extensions instead of an outbound
 * webhook.
 *
 * <p>Strategy configuration JSON:</p>
 * <pre>
 * {
 *   "workflowRef":        "preview.yml",                  // workflow file (GH/Gitea) | trigger token (GitLab) | pipeline pattern (Bitbucket)
 *   "refTemplate":        "refs/heads/{branch}",          // optional, default = "refs/heads/{branch}"; MUST resolve to a branch or tag on the remote — Gitea/GitLab/Bitbucket reject "refs/pull/N/head"; only GitHub Actions also accepts that form (for fork PRs)
 *   "previewUrlOutput":   "preview_url",                  // optional, key into getWorkflowRunOutputs(...) (GitLab only)
 *   "pollIntervalSeconds": 15,                            // optional, default 15 (clamped 5..120)
 *   "inputs": {                                           // optional, extra inputs/variables for the CI dispatch
 *     "preview_branch": "pr-{prNumber}",
 *     "callbackUrl":   "{callbackUrl}",
 *     "callbackSecret":"{callbackSecret}"
 *   }
 * }
 * </pre>
 *
 * <p>The strategy is <em>asynchronous</em>: {@link #trigger(DeploymentRequest)}
 * dispatches and immediately returns {@link DeploymentResult#pending(String)}.
 * The {@link CiActionPoller} drives the run forward by calling
 * {@link RepositoryApiClient#getWorkflowRun(String, String, String)} on a
 * scheduled cadence and publishing a callback via
 * {@link DeploymentCallbackNotifier} when the workflow reaches a terminal
 * state. We therefore declare {@link #awaitsCallback()} {@code = true} so
 * the {@link DeploymentOrchestrator} blocks on the existing notifier
 * mechanism — see {@code doc/PR_WORKFLOWS_CI_ACTIONS.md}.</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class CiActionTriggerStrategy implements DeploymentStrategy {

    public static final String CONFIG_WORKFLOW_REF = "workflowRef";
    public static final String CONFIG_REF_TEMPLATE = "refTemplate";
    public static final String CONFIG_PREVIEW_URL_OUTPUT = "previewUrlOutput";
    public static final String CONFIG_POLL_INTERVAL_SECONDS = "pollIntervalSeconds";
    public static final String CONFIG_INPUTS = "inputs";

    public static final String HANDLE_STRATEGY = "strategy";
    public static final String HANDLE_PROVIDER = "provider";
    public static final String HANDLE_RUN_ID = "runId";
    public static final String HANDLE_OWNER = "owner";
    public static final String HANDLE_REPO = "repo";
    public static final String HANDLE_WORKFLOW_REF = "workflowRef";
    public static final String HANDLE_PREVIEW_URL_OUTPUT = "previewUrlOutput";
    public static final String HANDLE_INTEGRATION_ID = "integrationId";
    public static final String HANDLE_POLL_INTERVAL = "pollIntervalSeconds";

    static final String DEFAULT_REF_TEMPLATE = "refs/heads/{branch}";
    public static final int DEFAULT_POLL_INTERVAL_SECONDS = 15;
    static final int MIN_POLL_INTERVAL_SECONDS = 5;
    static final int MAX_POLL_INTERVAL_SECONDS = 120;

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    private final CiWorkflowDispatcher dispatcher;

    @Override
    public DeploymentStrategyType typeKey() {
        return DeploymentStrategyType.CI_ACTION;
    }

    /**
     * Returns {@code true}: the per-run {@link DeploymentOrchestrator} thread
     * blocks on the {@link DeploymentCallbackNotifier} queue and
     * {@link CiActionPoller} pushes the result through it once the polled
     * CI run reports a terminal state.
     */
    @Override
    public boolean awaitsCallback() {
        return true;
    }

    @Override
    public DeploymentResult trigger(DeploymentRequest request) {
        return dispatcher.dispatch(request, DeploymentStrategyType.CI_ACTION, DEFAULT_REF_TEMPLATE, null);
    }

    @Override
    public void teardown(PrWorkflowRun run) {
        // CI providers tear down their own runners when the pipeline ends.
        // The poller drops the handle from its in-memory map automatically
        // on terminal status; nothing to do here.
    }

    // ---- public for the poller / tests ----

    /** Parsed view of the handle JSON written by {@link #trigger(DeploymentRequest)}. */
    public record Handle(
            RepositoryType provider,
            Long integrationId,
            String owner,
            String repo,
            String workflowRef,
            String runId,
            String previewUrlOutput,
            int pollIntervalSeconds) {

        public boolean isComplete() {
            return provider != null && integrationId != null && owner != null && repo != null
                    && runId != null && !runId.isBlank();
        }
    }

    public static Optional<Handle> parseHandle(String handleJson) {
        if (handleJson == null || handleJson.isBlank()) return Optional.empty();
        try {
            JsonNode node = OBJECT_MAPPER.readTree(handleJson);
            if (!node.isObject()) return Optional.empty();
            String strategy = JsonNodes.textOrNull(node, HANDLE_STRATEGY);
            if (!DeploymentStrategyType.CI_ACTION.key().equalsIgnoreCase(strategy)
                    && !DeploymentStrategyType.CI_ACTION_CVE_REPORT.key().equalsIgnoreCase(strategy)) {
                return Optional.empty();
            }
            RepositoryType provider = null;
            String providerStr = JsonNodes.textOrNull(node, HANDLE_PROVIDER);
            if (providerStr != null) {
                try {
                    provider = RepositoryType.valueOf(providerStr);
                } catch (IllegalArgumentException ignored) {
                    return Optional.empty();
                }
            }
            JsonNode intIdNode = node.get(HANDLE_INTEGRATION_ID);
            Long integrationId = (intIdNode != null && intIdNode.canConvertToLong()) ? intIdNode.asLong() : null;
            int pollInterval = JsonNodes.intOr(node, HANDLE_POLL_INTERVAL, DEFAULT_POLL_INTERVAL_SECONDS);
            Handle handle = new Handle(
                    provider,
                    integrationId,
                    JsonNodes.textOrNull(node, HANDLE_OWNER),
                    JsonNodes.textOrNull(node, HANDLE_REPO),
                    JsonNodes.textOrNull(node, HANDLE_WORKFLOW_REF),
                    JsonNodes.textOrNull(node, HANDLE_RUN_ID),
                    JsonNodes.textOrNull(node, HANDLE_PREVIEW_URL_OUTPUT),
                    clampPollInterval(pollInterval));
            return handle.isComplete() ? Optional.of(handle) : Optional.empty();
        } catch (Exception e) {
            return Optional.empty();
        }
    }

    // ---- internals ----

    static String applyPlaceholders(String template, DeploymentRequest request) {
        return CiWorkflowDispatcher.applyPlaceholders(template, request);
    }

    public static int clampPollInterval(int seconds) {
        if (seconds < MIN_POLL_INTERVAL_SECONDS) return MIN_POLL_INTERVAL_SECONDS;
        return Math.min(seconds, MAX_POLL_INTERVAL_SECONDS);
    }
}

