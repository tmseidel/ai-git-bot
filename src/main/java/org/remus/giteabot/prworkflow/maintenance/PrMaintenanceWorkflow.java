package org.remus.giteabot.prworkflow.maintenance;

import org.remus.giteabot.admin.entity.Bot;
import org.remus.giteabot.event.model.WebhookEventKind;
import org.remus.giteabot.prworkflow.PrWorkflow;
import org.remus.giteabot.prworkflow.config.WorkflowSelectionService;
import org.remus.giteabot.prworkflow.model.PrWorkflowCategory;
import org.remus.giteabot.prworkflow.model.PrWorkflowContext;
import org.remus.giteabot.prworkflow.model.WorkflowParamField;
import org.remus.giteabot.prworkflow.model.WorkflowParamsSchema;
import org.remus.giteabot.prworkflow.model.WorkflowResult;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

/**
 * {@link PrWorkflow} that maintains a pull request's head branch.
 *
 * <ul>
 *   <li>Bringing it up to date with its base branch (#703): it merges the base into the head and
 *       pushes the merge commit; when the merge conflicts, an agent resolves the conflicted files,
 *       and server-side checks decide whether the resolution is pushed. When the conflicts cannot
 *       be resolved safely, nothing is pushed and the pull request is handed over to a human.
 *       Runs when the bot is assigned to the pull request ({@link #runsOn}) and on
 *       {@code @bot resolve-conflicts}.</li>
 *   <li>Fixing agentic-review findings (#723) on {@code @bot fix O12-F3}: the coding agent fixes
 *       the referenced findings and one commit is pushed ({@link FindingFixService}). The command
 *       passes the references as the {@link #HINT_FINDINGS} hint.</li>
 * </ul>
 *
 * <p>Never runs on opened or synchronized pull requests, so its own push does not start it
 * again. Never rewrites history: plain commits and pushes, never a rebase or a forced push.</p>
 */
@Component
public class PrMaintenanceWorkflow implements PrWorkflow {

    public static final String KEY = "pr-maintenance";

    /** Run hint of {@code @bot fix}: the finding references, separated by spaces. */
    public static final String HINT_FINDINGS = "findings";

    static final int DEFAULT_MAX_CONFLICTED_FILES = 20;
    static final int ABSOLUTE_MAX_CONFLICTED_FILES = 200;
    static final int DEFAULT_MAX_FINDINGS_PER_FIX = 5;
    static final int ABSOLUTE_MAX_FINDINGS_PER_FIX = 20;

    private final PrMaintenanceServiceFactory serviceFactory;
    private final WorkflowSelectionService selectionService;

    public PrMaintenanceWorkflow(PrMaintenanceServiceFactory serviceFactory,
                                 @Lazy WorkflowSelectionService selectionService) {
        this.serviceFactory = serviceFactory;
        this.selectionService = selectionService;
    }

    @Override
    public String key() {
        return KEY;
    }

    @Override
    public String displayName() {
        return "PR Maintenance";
    }

    @Override
    public String description() {
        return "Brings a pull request up to date with its base branch when the bot is assigned to it or on "
                + "@bot resolve-conflicts: merges the base branch into the head branch and pushes the merge "
                + "commit. Merge conflicts are resolved by the bot's coding agent, the same way it implements "
                + "issues (file tools and validation); the merge is pushed only when the agent finished and no "
                + "conflict markers are left, otherwise nothing is pushed and the pull request is handed over to "
                + "a human. On @bot fix O12-F3 the coding agent fixes the referenced agentic-review findings and "
                + "the fix is pushed as one commit when the agent finished with changes and validation passed. "
                + "Never rebases or force-pushes.";
    }

    @Override
    public PrWorkflowCategory category() {
        return PrWorkflowCategory.CUSTOM;
    }

    /** Only the assignment of the bot starts this workflow automatically (plus its slash command). */
    @Override
    public boolean runsOn(WebhookEventKind trigger) {
        return trigger == WebhookEventKind.PR_ASSIGNED;
    }

    @Override
    public WorkflowParamsSchema paramsSchema() {
        return WorkflowParamsSchema.of(
                new WorkflowParamField(PrMaintenanceParam.MAX_CONFLICTED_FILES,
                        "Max conflicted files",
                        WorkflowParamField.ParamType.INTEGER, false,
                        String.valueOf(DEFAULT_MAX_CONFLICTED_FILES),
                        "Upper bound on the conflicted files the agent resolves (1-"
                                + ABSOLUTE_MAX_CONFLICTED_FILES + "). With more conflicted files the pull "
                                + "request is handed over to a human without an AI request.",
                        1L, (long) ABSOLUTE_MAX_CONFLICTED_FILES),
                new WorkflowParamField(PrMaintenanceParam.MAX_FINDINGS_PER_FIX,
                        "Max findings per fix",
                        WorkflowParamField.ParamType.INTEGER, false,
                        String.valueOf(DEFAULT_MAX_FINDINGS_PER_FIX),
                        "Upper bound on the finding references one @bot fix command may name (1-"
                                + ABSOLUTE_MAX_FINDINGS_PER_FIX + "). A command with more is refused without an "
                                + "AI request.",
                        1L, (long) ABSOLUTE_MAX_FINDINGS_PER_FIX));
    }

    @Override
    public WorkflowResult run(PrWorkflowContext context) {
        Bot bot = context.bot();
        Map<String, Object> params = bot.getWorkflowConfiguration() == null
                ? Map.of()
                : selectionService.resolveParams(bot.getWorkflowConfiguration().getId(), KEY);
        int maxConflictedFiles = Math.clamp(
                PrMaintenanceParam.MAX_CONFLICTED_FILES.readInt(params, DEFAULT_MAX_CONFLICTED_FILES),
                1, ABSOLUTE_MAX_CONFLICTED_FILES);

        context.requireActive("before running pr-maintenance workflow");
        String findings = context.hint(HINT_FINDINGS);
        PrMaintenanceService.Result result;
        if (findings != null) {
            int maxFindings = Math.clamp(
                    PrMaintenanceParam.MAX_FINDINGS_PER_FIX.readInt(params, DEFAULT_MAX_FINDINGS_PER_FIX),
                    1, ABSOLUTE_MAX_FINDINGS_PER_FIX);
            result = serviceFactory.createFindingFix(bot).run(new FindingFixService.Request(context,
                    List.of(findings.trim().split("\\s+")), maxFindings));
        } else {
            result = serviceFactory.create(bot).run(new PrMaintenanceService.Request(context, maxConflictedFiles));
        }
        return switch (result.status()) {
            case SUCCESS -> WorkflowResult.success(result.summary());
            case SKIPPED -> WorkflowResult.skipped(result.summary());
            case FAILED -> WorkflowResult.failed(result.summary());
        };
    }
}
