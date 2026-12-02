package org.remus.giteabot.prworkflow.deployment;

import lombok.RequiredArgsConstructor;
import org.remus.giteabot.prworkflow.deployment.model.DeploymentRequest;
import org.remus.giteabot.prworkflow.deployment.model.DeploymentResult;
import org.remus.giteabot.prworkflow.deployment.model.DeploymentStrategyType;
import org.remus.giteabot.util.JsonNodes;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * {@code CI_ACTION_CVE_REPORT}: dispatches a provider-native CI job that scans the pull request's
 * base and head commits for known vulnerabilities and uploads one report per commit to
 * {@code POST /api/workflow-report/{runId}/{secret}?role=base|head} (#619).
 *
 * <p>Configured like {@code CI_ACTION} (same {@code workflowRef}, {@code refTemplate},
 * {@code pollIntervalSeconds} and {@code inputs}), with two differences:</p>
 * <ul>
 *     <li>{@code refTemplate} defaults to {@code refs/heads/{defaultBranch}}: the job definition
 *     comes from trusted code, not from the pull request, which could otherwise rewrite the job
 *     and read the upload secret. The job checks out {@code {baseSha}} and {@code {headSha}}
 *     itself.</li>
 *     <li>The inputs must hand {@code {reportUploadUrl}} to the job.</li>
 * </ul>
 *
 * <p>The dispatch is shared with {@link CiActionTriggerStrategy} through
 * {@link CiWorkflowDispatcher}; the handle additionally records the pinned commits, which the
 * upload endpoint compares with the commit a report names. {@link #awaitsCallback()} is
 * {@code false}: the {@code cve-impact} workflow waits for both reports itself, re-checking the
 * stored scans, because one report alone is not a result. {@link CiActionPoller} still watches the
 * CI run and reports a failed job.</p>
 */
@Component
@RequiredArgsConstructor
public class CiActionCveReportStrategy implements DeploymentStrategy {

    public static final String DEFAULT_REF_TEMPLATE = "refs/heads/{defaultBranch}";
    public static final int DEFAULT_TIMEOUT_SECONDS = 900;

    public static final String HANDLE_BASE_SHA = "baseSha";
    public static final String HANDLE_HEAD_SHA = "headSha";

    /** Placeholders that make the CI job definition come from the pull request's own branch. */
    private static final List<String> PR_CONTROLLED_REF_MARKERS = List.of(
            "{branch}", "{headref}", "{sha}", "{headsha}", "refs/pull/", "refs/merge-requests/");

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    private final CiWorkflowDispatcher dispatcher;

    @Override
    public DeploymentStrategyType typeKey() {
        return DeploymentStrategyType.CI_ACTION_CVE_REPORT;
    }

    @Override
    public DeploymentResult trigger(DeploymentRequest request) {
        return dispatcher.dispatch(request, DeploymentStrategyType.CI_ACTION_CVE_REPORT, DEFAULT_REF_TEMPLATE,
                handle -> {
                    handle.put(HANDLE_BASE_SHA, request.baseSha());
                    handle.put(HANDLE_HEAD_SHA, request.sha());
                });
    }

    /** The commits a run's CVE scan was dispatched for, read from its deployment handle. */
    public record PinnedCommits(String baseSha, String headSha) {
    }

    /** The pinned commits of a {@code CI_ACTION_CVE_REPORT} handle; empty for any other handle. */
    public static Optional<PinnedCommits> pinnedCommits(String handleJson) {
        if (handleJson == null || handleJson.isBlank()) {
            return Optional.empty();
        }
        try {
            JsonNode node = OBJECT_MAPPER.readTree(handleJson);
            if (!DeploymentStrategyType.CI_ACTION_CVE_REPORT.key().equalsIgnoreCase(
                    JsonNodes.textOrNull(node, CiActionTriggerStrategy.HANDLE_STRATEGY))) {
                return Optional.empty();
            }
            return Optional.of(new PinnedCommits(JsonNodes.strippedTextOrNull(node, HANDLE_BASE_SHA),
                    JsonNodes.strippedTextOrNull(node, HANDLE_HEAD_SHA)));
        } catch (Exception e) {
            return Optional.empty();
        }
    }

    /**
     * Config errors that make a target of this type unusable: invalid JSON, a missing
     * {@code workflowRef}, unknown placeholders, or inputs that never pass {@code {reportUploadUrl}}
     * to the CI job.
     */
    public static List<String> configErrors(String configJson) {
        List<String> errors = new ArrayList<>();
        JsonNode config;
        try {
            config = CiWorkflowDispatcher.parseConfig(configJson);
        } catch (Exception e) {
            errors.add("config is not valid JSON: " + e.getMessage());
            return errors;
        }
        if (!config.isObject()) {
            errors.add("config must be a JSON object");
            return errors;
        }
        String workflowRef = JsonNodes.strippedTextOrNull(config, CiActionTriggerStrategy.CONFIG_WORKFLOW_REF);
        if (workflowRef == null) {
            errors.add("'" + CiActionTriggerStrategy.CONFIG_WORKFLOW_REF + "' is required");
        }
        String refTemplate = JsonNodes.textOrNull(config, CiActionTriggerStrategy.CONFIG_REF_TEMPLATE);
        for (String unknown : CiWorkflowDispatcher.unknownPlaceholders(refTemplate)) {
            errors.add("'" + CiActionTriggerStrategy.CONFIG_REF_TEMPLATE + "' uses the unknown placeholder {"
                    + unknown + "}");
        }
        JsonNode inputs = config.get(CiActionTriggerStrategy.CONFIG_INPUTS);
        boolean passesUploadUrl = false;
        if (inputs != null && !inputs.isNull()) {
            if (!inputs.isObject()) {
                errors.add("'" + CiActionTriggerStrategy.CONFIG_INPUTS + "' must be a JSON object");
            } else {
                for (var entry : inputs.properties()) {
                    String value = entry.getValue() == null ? "" : entry.getValue().asString("");
                    passesUploadUrl |= value.contains("{reportUploadUrl}");
                    for (String unknown : CiWorkflowDispatcher.unknownPlaceholders(value)) {
                        errors.add("input '" + entry.getKey() + "' uses the unknown placeholder {" + unknown + "}");
                    }
                }
            }
        }
        if (!passesUploadUrl) {
            errors.add("'" + CiActionTriggerStrategy.CONFIG_INPUTS
                    + "' must pass {reportUploadUrl} to the CI job, e.g. \"report_url\": \"{reportUploadUrl}\"");
        }
        return errors;
    }

    /**
     * Config choices that work but weaken the security model: a {@code refTemplate} that takes the
     * CI job definition from the pull request's branch lets the pull request rewrite the scan job
     * and read the upload secret.
     */
    public static List<String> configWarnings(String configJson) {
        JsonNode config;
        try {
            config = CiWorkflowDispatcher.parseConfig(configJson);
        } catch (Exception e) {
            return List.of();
        }
        String refTemplate = JsonNodes.textOrNull(config, CiActionTriggerStrategy.CONFIG_REF_TEMPLATE);
        if (refTemplate == null) {
            return List.of();
        }
        String lower = refTemplate.toLowerCase(Locale.ROOT);
        if (PR_CONTROLLED_REF_MARKERS.stream().anyMatch(lower::contains)) {
            return List.of("'" + CiActionTriggerStrategy.CONFIG_REF_TEMPLATE + "' (" + refTemplate
                    + ") runs the scan job as defined on the pull request's branch: a pull request can then"
                    + " change the job and read the report upload secret. Prefer refs/heads/{defaultBranch}.");
        }
        return List.of();
    }
}
