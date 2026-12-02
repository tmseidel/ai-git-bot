package org.remus.giteabot.prworkflow.deployment;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.remus.giteabot.admin.BotRepository;
import org.remus.giteabot.admin.RepositoryPlatformFactory;
import org.remus.giteabot.admin.entity.Bot;
import org.remus.giteabot.admin.entity.GitIntegration;
import org.remus.giteabot.prworkflow.deployment.model.DeploymentRequest;
import org.remus.giteabot.prworkflow.deployment.model.DeploymentResult;
import org.remus.giteabot.prworkflow.deployment.model.DeploymentStrategyType;
import org.remus.giteabot.repository.RepositoryApiClient;
import org.remus.giteabot.repository.model.WorkflowDispatchRequest;
import org.remus.giteabot.util.JsonNodes;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Dispatches a provider-native CI workflow for a {@link DeploymentRequest} — the part shared by
 * {@link CiActionTriggerStrategy} ({@code CI_ACTION}) and {@link CiActionCveReportStrategy}
 * ({@code CI_ACTION_CVE_REPORT}). Parses the target's config JSON, resolves the git ref and the
 * dispatch inputs (with {@link #applyPlaceholders placeholders}), calls
 * {@link RepositoryApiClient#dispatchWorkflow} and returns a pending result whose handle the
 * {@link CiActionPoller} understands.
 *
 * <p>Never logs the rendered inputs: they carry the per-run secret of the callback and report
 * upload URLs.</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class CiWorkflowDispatcher {

    /** Every placeholder {@link #applyPlaceholders} replaces. */
    public static final List<String> PLACEHOLDERS = List.of(
            "prNumber", "sha", "branch", "repoOwner", "repoName", "runId", "callbackUrl",
            "callbackSecret", "baseSha", "baseRef", "headSha", "headRef", "defaultBranch",
            "reportUploadUrl");

    private static final Pattern PLACEHOLDER = Pattern.compile("\\{([A-Za-z]+)}");
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    private final BotRepository botRepository;
    private final RepositoryPlatformFactory repositoryPlatformFactory;

    /**
     * Dispatches the CI workflow configured on the request's target.
     *
     * @param request            the deployment request
     * @param type               strategy type recorded in the handle (and used in messages)
     * @param defaultRefTemplate ref template used when the config has no {@code refTemplate}
     * @param handleExtras       adds strategy-specific fields to the handle; may be {@code null}
     */
    public DeploymentResult dispatch(DeploymentRequest request, DeploymentStrategyType type,
                                     String defaultRefTemplate, Consumer<ObjectNode> handleExtras) {
        JsonNode config;
        try {
            config = parseConfig(request.target().getConfigJson());
        } catch (Exception e) {
            return DeploymentResult.rejected(type.key() + " config is not valid JSON: " + e.getMessage());
        }

        String workflowRef = JsonNodes.textOrNull(config, CiActionTriggerStrategy.CONFIG_WORKFLOW_REF);
        if (workflowRef == null || workflowRef.isBlank()) {
            return DeploymentResult.rejected(type.key() + " config is missing '"
                    + CiActionTriggerStrategy.CONFIG_WORKFLOW_REF + "'");
        }

        Bot bot = botRepository.findByIdWithIntegrations(request.run().getBotId()).orElse(null);
        if (bot == null) {
            return DeploymentResult.rejected("Bot id=" + request.run().getBotId() + " no longer exists");
        }
        GitIntegration integration = bot.getGitIntegration();
        if (integration == null) {
            return DeploymentResult.rejected("Bot '" + bot.getName() + "' has no Git integration configured");
        }
        RepositoryApiClient client = repositoryPlatformFactory.getApiClient(integration);

        String refTemplate = textOr(config, CiActionTriggerStrategy.CONFIG_REF_TEMPLATE, defaultRefTemplate);
        String gitRef = applyPlaceholders(refTemplate, request);
        Map<String, String> inputs = renderInputs(config.get(CiActionTriggerStrategy.CONFIG_INPUTS), request);
        int pollIntervalSeconds = CiActionTriggerStrategy.clampPollInterval(JsonNodes.intOr(config,
                CiActionTriggerStrategy.CONFIG_POLL_INTERVAL_SECONDS,
                CiActionTriggerStrategy.DEFAULT_POLL_INTERVAL_SECONDS));
        String previewUrlOutput = textOr(config, CiActionTriggerStrategy.CONFIG_PREVIEW_URL_OUTPUT, "preview_url");

        String runId;
        try {
            runId = client.dispatchWorkflow(new WorkflowDispatchRequest(
                    request.repoOwner(), request.repoName(), workflowRef, gitRef, inputs));
        } catch (UnsupportedOperationException e) {
            return DeploymentResult.rejected("Provider '" + integration.getProviderType()
                    + "' does not support " + type.key() + " dispatch yet");
        } catch (Exception e) {
            log.warn("{} dispatch failed for run id={} pr=#{} workflow={}: {}",
                    type.key(), request.run().getId(), request.prNumber(), workflowRef, e.getMessage());
            return DeploymentResult.failed("CI dispatch failed: " + e.getMessage(), "{}");
        }

        ObjectNode handle = OBJECT_MAPPER.createObjectNode();
        handle.put(CiActionTriggerStrategy.HANDLE_STRATEGY, type.key());
        handle.put(CiActionTriggerStrategy.HANDLE_PROVIDER, integration.getProviderType().name());
        handle.put(CiActionTriggerStrategy.HANDLE_INTEGRATION_ID, integration.getId());
        handle.put(CiActionTriggerStrategy.HANDLE_OWNER, request.repoOwner());
        handle.put(CiActionTriggerStrategy.HANDLE_REPO, request.repoName());
        handle.put(CiActionTriggerStrategy.HANDLE_WORKFLOW_REF, workflowRef);
        handle.put(CiActionTriggerStrategy.HANDLE_RUN_ID, runId);
        handle.put(CiActionTriggerStrategy.HANDLE_PREVIEW_URL_OUTPUT, previewUrlOutput);
        handle.put(CiActionTriggerStrategy.HANDLE_POLL_INTERVAL, pollIntervalSeconds);
        if (handleExtras != null) {
            handleExtras.accept(handle);
        }
        log.info("{} dispatched workflow '{}' (run id={}) for PR #{} on {}/{} (ref={})",
                type.key(), workflowRef, runId, request.prNumber(), request.repoOwner(),
                request.repoName(), gitRef);
        return DeploymentResult.pending(writeHandle(handle));
    }

    /** Parses a target's config JSON; blank means an empty object. */
    static JsonNode parseConfig(String raw) {
        return (raw == null || raw.isBlank())
                ? OBJECT_MAPPER.createObjectNode()
                : OBJECT_MAPPER.readTree(raw);
    }

    /** Replaces every known placeholder in {@code template}; unknown ones stay as they are. */
    public static String applyPlaceholders(String template, DeploymentRequest request) {
        if (template == null) return "";
        return template
                .replace("{prNumber}", String.valueOf(request.prNumber()))
                .replace("{sha}", nullToEmpty(request.sha()))
                .replace("{headSha}", nullToEmpty(request.sha()))
                .replace("{branch}", nullToEmpty(request.branch()))
                .replace("{headRef}", nullToEmpty(request.branch()))
                .replace("{baseSha}", nullToEmpty(request.baseSha()))
                .replace("{baseRef}", nullToEmpty(request.baseRef()))
                .replace("{defaultBranch}", nullToEmpty(request.defaultBranch()))
                .replace("{repoOwner}", nullToEmpty(request.repoOwner()))
                .replace("{repoName}", nullToEmpty(request.repoName()))
                .replace("{runId}", String.valueOf(request.run().getId()))
                .replace("{callbackUrl}", nullToEmpty(request.callbackUrl()))
                .replace("{reportUploadUrl}", nullToEmpty(request.reportUploadUrl()))
                .replace("{callbackSecret}", nullToEmpty(request.run().getCallbackSecret()));
    }

    /** The {@code {name}} placeholders in {@code template} that {@link #applyPlaceholders} does not know. */
    public static List<String> unknownPlaceholders(String template) {
        if (template == null) {
            return List.of();
        }
        Matcher matcher = PLACEHOLDER.matcher(template);
        List<String> unknown = new ArrayList<>();
        while (matcher.find()) {
            if (!PLACEHOLDERS.contains(matcher.group(1)) && !unknown.contains(matcher.group(1))) {
                unknown.add(matcher.group(1));
            }
        }
        return unknown;
    }

    private Map<String, String> renderInputs(JsonNode inputsNode, DeploymentRequest request) {
        if (inputsNode == null || !inputsNode.isObject()) return Map.of();
        Map<String, String> out = new LinkedHashMap<>();
        inputsNode.properties().forEach(entry -> {
            String value = entry.getValue() == null || entry.getValue().isNull()
                    ? "" : entry.getValue().asString("");
            out.put(entry.getKey(), applyPlaceholders(value, request));
        });
        return out;
    }

    private static String writeHandle(ObjectNode handle) {
        try {
            return OBJECT_MAPPER.writeValueAsString(handle);
        } catch (Exception e) {
            return "{}";
        }
    }

    private static String textOr(JsonNode node, String field, String fallback) {
        String v = JsonNodes.textOrNull(node, field);
        return (v == null || v.isBlank()) ? fallback : v;
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }
}
