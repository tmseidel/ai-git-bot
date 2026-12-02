package org.remus.giteabot.prworkflow.cveimpact;

import lombok.extern.slf4j.Slf4j;
import org.remus.giteabot.admin.entity.Bot;
import org.remus.giteabot.prworkflow.PrWorkflow;
import org.remus.giteabot.prworkflow.config.DeploymentTargetRepository;
import org.remus.giteabot.prworkflow.config.WorkflowParamsValidator;
import org.remus.giteabot.prworkflow.config.WorkflowSelectionService;
import org.remus.giteabot.prworkflow.config.entity.DeploymentTarget;
import org.remus.giteabot.prworkflow.deployment.model.DeploymentStrategyType;
import org.remus.giteabot.prworkflow.model.PrWorkflowCategory;
import org.remus.giteabot.prworkflow.model.PrWorkflowContext;
import org.remus.giteabot.prworkflow.model.WorkflowParamField;
import org.remus.giteabot.prworkflow.model.WorkflowParamsSchema;
import org.remus.giteabot.prworkflow.model.WorkflowResult;
import org.remus.giteabot.security.model.VulnerabilitySeverity;
import org.remus.giteabot.util.GlobSet;
import org.remus.giteabot.util.Globs;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * {@link PrWorkflow} {@code cve-impact} (#619): answers for every pull request whether it fixes a
 * known vulnerability and whether it makes the software affected by one.
 *
 * <p>The bot does not scan. A {@code CI_ACTION_CVE_REPORT} deployment target — chosen in this
 * workflow's parameters, so it runs next to workflows using the bot's own target — dispatches a CI
 * job that scans the PR's base and head commits and uploads both reports to
 * {@code /api/workflow-report/{runId}/{secret}}. Versions, IDs and severities always come from the
 * scanner; the base/head comparison is deterministic and stored as structured data before the PR
 * comment is rendered from it.</p>
 *
 * <p>Category {@link PrWorkflowCategory#SECURITY}: opt-in per workflow configuration. The run waits
 * for CI without holding the bot's AI concurrency slot ({@link #holdsAiPermitForWholeRun()}).</p>
 */
@Slf4j
@Component
public class CveImpactWorkflow implements PrWorkflow {

    public static final String KEY = "cve-impact";

    static final String DEFAULT_SKIP_PATH_PATTERNS = "**/*.md, doc/**, docs/**, **/*.txt";
    static final VulnerabilitySeverity DEFAULT_MIN_SEVERITY = VulnerabilitySeverity.LOW;
    static final long DEFAULT_MAX_REPORT_BYTES = CveReportIntakeService.DEFAULT_MAX_REPORT_BYTES;

    private final CveImpactServiceFactory serviceFactory;
    private final WorkflowSelectionService selectionService;
    private final DeploymentTargetRepository deploymentTargetRepository;

    public CveImpactWorkflow(CveImpactServiceFactory serviceFactory,
                             @Lazy WorkflowSelectionService selectionService,
                             DeploymentTargetRepository deploymentTargetRepository) {
        this.serviceFactory = serviceFactory;
        this.selectionService = selectionService;
        this.deploymentTargetRepository = deploymentTargetRepository;
    }

    @Override
    public String key() {
        return KEY;
    }

    @Override
    public String displayName() {
        return "CVE Impact";
    }

    @Override
    public String description() {
        return "Lets the repository's CI scan the pull request's base and head commits for known vulnerabilities "
                + "(Trivy, Grype, osv-scanner, ...), compares both scans and reports which vulnerabilities the pull "
                + "request fixes, introduces or leaves affected. Needs a CI_ACTION_CVE_REPORT deployment target.";
    }

    @Override
    public PrWorkflowCategory category() {
        return PrWorkflowCategory.SECURITY;
    }

    /** The run mostly waits for CI and makes no AI request in this release. */
    @Override
    public boolean holdsAiPermitForWholeRun() {
        return false;
    }

    @Override
    public WorkflowParamsSchema paramsSchema() {
        return WorkflowParamsSchema.of(
                WorkflowParamField.deploymentTarget(CveImpactParam.CVE_REPORT_TARGET,
                        "CVE report target", true,
                        "The CI_ACTION_CVE_REPORT deployment target whose CI job scans base and head and uploads "
                                + "the reports. Only targets of that type are listed.",
                        DeploymentStrategyType.CI_ACTION_CVE_REPORT),
                new WorkflowParamField(CveImpactParam.SKIP_PATH_PATTERNS,
                        "Skip path patterns",
                        WorkflowParamField.ParamType.TEXT, false,
                        DEFAULT_SKIP_PATH_PATTERNS,
                        "Newline- or comma-separated glob patterns. When every changed file of a pull request "
                                + "matches, no scan is dispatched and no comment is posted."),
                new WorkflowParamField(CveImpactParam.MIN_SEVERITY,
                        "Minimum listed severity",
                        false,
                        DEFAULT_MIN_SEVERITY.name().toLowerCase(Locale.ROOT),
                        "Changes below this severity are counted in the comment but not listed.",
                        List.of(
                                new WorkflowParamField.EnumOption("critical", "Critical", null),
                                new WorkflowParamField.EnumOption("high", "High", null),
                                new WorkflowParamField.EnumOption("medium", "Medium", null),
                                new WorkflowParamField.EnumOption("low", "Low", "List every change (default)."))),
                new WorkflowParamField(CveImpactParam.MAX_REPORT_BYTES,
                        "Max report size (bytes)",
                        WorkflowParamField.ParamType.INTEGER, false,
                        String.valueOf(DEFAULT_MAX_REPORT_BYTES),
                        "Upper bound for one uploaded report (1 MB to 50 MB); larger uploads are rejected with 413.",
                        CveReportIntakeService.MIN_MAX_REPORT_BYTES,
                        CveReportIntakeService.ABSOLUTE_MAX_REPORT_BYTES),
                new WorkflowParamField(CveImpactParam.COMMENT_WHEN_UNAFFECTED,
                        "Comment when unaffected",
                        WorkflowParamField.ParamType.BOOLEAN, false,
                        "false",
                        "Also post a comment when the pull request changes no vulnerability.")
        );
    }

    /**
     * Rejects a missing target, an unknown one, and one of another strategy type — also for
     * configuration imports, which only run this check.
     */
    @Override
    public List<String> validateParams(Map<String, String> params) {
        String target = params == null ? null : params.get(CveImpactParam.CVE_REPORT_TARGET.key());
        return WorkflowParamsValidator.deploymentTargetErrors("CVE report target", target,
                DeploymentStrategyType.CI_ACTION_CVE_REPORT,
                name -> deploymentTargetRepository.findByName(name).map(DeploymentTarget::getStrategyType));
    }

    @Override
    public WorkflowResult run(PrWorkflowContext context) {
        Bot bot = context.bot();
        Map<String, Object> params = bot.getWorkflowConfiguration() == null
                ? Map.of()
                : selectionService.resolveParams(bot.getWorkflowConfiguration().getId(), KEY);

        String targetName = stringParam(params, CveImpactParam.CVE_REPORT_TARGET.key(), null);
        GlobSet skipGlobs = GlobSet.ofValid(Globs.splitList(
                        stringParam(params, CveImpactParam.SKIP_PATH_PATTERNS.key(), DEFAULT_SKIP_PATH_PATTERNS)),
                problem -> log.warn("cve-impact: ignoring skip path pattern. {}", problem));
        VulnerabilitySeverity minSeverity = severityParam(params, DEFAULT_MIN_SEVERITY);
        boolean commentWhenUnaffected = Boolean.TRUE.equals(params.get(CveImpactParam.COMMENT_WHEN_UNAFFECTED.key()));

        context.requireActive("before running cve-impact workflow");
        CveImpactService.Result result = serviceFactory.create(bot).run(new CveImpactService.Request(
                context, targetName, skipGlobs, minSeverity, commentWhenUnaffected));
        return switch (result.status()) {
            case SUCCESS -> WorkflowResult.success(result.summary());
            case SKIPPED -> WorkflowResult.skipped(result.summary());
            case FAILED -> WorkflowResult.failed(result.summary());
        };
    }

    private static VulnerabilitySeverity severityParam(Map<String, Object> params, VulnerabilitySeverity fallback) {
        VulnerabilitySeverity parsed = VulnerabilitySeverity.fromText(
                stringParam(params, CveImpactParam.MIN_SEVERITY.key(), null));
        return parsed == VulnerabilitySeverity.UNKNOWN ? fallback : parsed;
    }

    private static String stringParam(Map<String, Object> params, String key, String fallback) {
        Object raw = params.get(key);
        return raw instanceof String s && !s.isBlank() ? s : fallback;
    }
}
