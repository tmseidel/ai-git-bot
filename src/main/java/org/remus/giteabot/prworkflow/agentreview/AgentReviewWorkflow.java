package org.remus.giteabot.prworkflow.agentreview;

import lombok.extern.slf4j.Slf4j;
import org.remus.giteabot.admin.entity.Bot;
import org.remus.giteabot.event.model.WebhookPayload;
import org.remus.giteabot.prworkflow.PrWorkflow;
import org.remus.giteabot.prworkflow.agentreview.model.AgentReviewLearningMode;
import org.remus.giteabot.prworkflow.agentreview.model.InlineCommentMode;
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

@Slf4j
@Component
public class AgentReviewWorkflow implements PrWorkflow {

    public static final String KEY = "agentic-review";

    private final AgentReviewServiceFactory serviceFactory;
    private final WorkflowSelectionService selectionService;

    public AgentReviewWorkflow(AgentReviewServiceFactory serviceFactory,
                               @Lazy WorkflowSelectionService selectionService) {
        this.serviceFactory = serviceFactory;
        this.selectionService = selectionService;
    }

    @Override public String key() { return KEY; }
    @Override public String displayName() { return "Agentic PR Review"; }
    @Override public String description() {
        return "Reviews the pull request with an LLM that can iteratively call read-only "
                + "repository and MCP tools, then records findings and an overall assessment "
                + "that the application renders as the review comment.";
    }
    @Override public PrWorkflowCategory category() { return PrWorkflowCategory.REVIEW; }

    @Override
    public WorkflowParamsSchema paramsSchema() {
        return WorkflowParamsSchema.of(
                new WorkflowParamField(AgentReviewParam.ENABLE_PROGRESS_COMMENTS,
                        "Show review progress",
                        WorkflowParamField.ParamType.BOOLEAN, false,
                        "false",
                        "Creates one progress comment and updates it during review or clarification."),
                new WorkflowParamField(AgentReviewParam.ENABLE_FORMAL_REVIEW_DECISION,
                        "Enable formal review decision",
                        WorkflowParamField.ParamType.BOOLEAN, false,
                        "false",
                        "Approve the pull request or request changes, not just comment. Changes "
                                + "are requested as soon as a severity has more findings than its "
                                + "limit below; otherwise the pull request is approved. With none of the "
                                + "severity limits set, or when the review is inconclusive, the bot "
                                + "only comments."),
                new WorkflowParamField(AgentReviewParam.BLOCKER_THRESHOLD,
                        "Blocker findings allowed",
                        WorkflowParamField.ParamType.INTEGER, false,
                        null,
                        "Changes are requested when the review has more BLOCKER findings than "
                                + "this; 0 means any BLOCKER finding requests changes. Leave empty to "
                                + "ignore BLOCKER findings."),
                new WorkflowParamField(AgentReviewParam.MEDIUM_THRESHOLD,
                        "Medium findings allowed",
                        WorkflowParamField.ParamType.INTEGER, false,
                        null,
                        "Changes are requested when the review has more MEDIUM findings than "
                                + "this; 0 means any MEDIUM finding requests changes. Leave empty to "
                                + "ignore MEDIUM findings."),
                new WorkflowParamField(AgentReviewParam.LOW_THRESHOLD,
                        "Low findings allowed",
                        WorkflowParamField.ParamType.INTEGER, false,
                        null,
                        "Changes are requested when the review has more LOW findings than "
                                + "this; 0 means any LOW finding requests changes. Leave empty to "
                                + "ignore LOW findings."),
                new WorkflowParamField(AgentReviewParam.INLINE_COMMENTS,
                        "Comments on changed lines",
                        false,
                        InlineCommentMode.OFF.name(),
                        "What the review posts on the changed lines, next to the code.",
                        List.of(new WorkflowParamField.EnumOption(InlineCommentMode.OFF.name(),
                                        "Off",
                                        "The review comment contains everything."),
                                new WorkflowParamField.EnumOption(InlineCommentMode.SUGGESTIONS.name(),
                                        "Suggested changes",
                                        """
                                        Suggested changes can be applied with one click. The review comment \
                                        still contains everything. No effect on Gitea, which cannot apply \
                                        suggested changes."""),
                                new WorkflowParamField.EnumOption(InlineCommentMode.FINDINGS.name(),
                                        "Findings",
                                        """
                                        Every finding is posted on its line or file, with its suggested change. The \
                                        review comment only lists these findings and contains in full those \
                                        that are not about a changed line."""))),
                new WorkflowParamField(AgentReviewParam.FEEDBACK_ENABLED,
                        "Collect review feedback",
                        WorkflowParamField.ParamType.BOOLEAN, false,
                        "false",
                        "Accept `@bot feedback …` commands on this bot's reviews, and store the task, "
                                + "diff, prompt and revisions a review was produced from so that "
                                + "feedback can later be analysed against what the bot actually saw. "
                                + "With this off, feedback commands are not recorded and no snapshot "
                                + "is kept; reviews are created identically."),
                new WorkflowParamField(AgentReviewParam.LEARNING_MODE,
                        "Learning mode",
                        false,
                        AgentReviewLearningMode.OFF.name(),
                        "How this bot's agentic reviews learn from feedback. This configuration is "
                                + "shared: the mode applies to every bot assigned to it, while each "
                                + "bot and repository keeps its own lessons.",
                        List.of(new WorkflowParamField.EnumOption(AgentReviewLearningMode.OFF.name(),
                                        "Off",
                                        "Record feedback (when collected) without creating or using "
                                                + "lessons. Stored lessons are kept."),
                                new WorkflowParamField.EnumOption(
                                        AgentReviewLearningMode.CURATED.name(),
                                        "Curated",
                                        "Learning maintainers write lessons from feedback and "
                                                + "activate them through Git comments. No AI "
                                                + "proposes or activates anything."))),
                new WorkflowParamField(AgentReviewParam.LEARNING_MAINTAINERS,
                        "Learning maintainers",
                        WorkflowParamField.ParamType.TEXT, false,
                        null,
                        "Git accounts allowed to propose, activate and disable lessons with "
                                + "`@bot learning …`, one per line. Empty means nobody: permission to "
                                + "give feedback is not permission to change what future reviews "
                                + "are told."));
    }

    @Override
    public List<String> validateParams(Map<String, String> params) {
        return AgentReviewLearningSettingsValidator.validate(params);
    }

    @Override
    public WorkflowResult run(PrWorkflowContext context) {
        Bot bot = context.bot();
        WebhookPayload payload = context.payload();

        String clarification = context.hint(PrWorkflowContext.HINT_AGENTIC_REVIEW_CLARIFICATION);
        if (clarification != null && !clarification.isBlank()) {
            return doClarification(context, clarification);
        }

        Map<String, Object> params = resolveParams(bot);
        boolean enableProgressComments = boolParam(params, AgentReviewParam.ENABLE_PROGRESS_COMMENTS, false);
        boolean enableFormalDecision = boolParam(params, AgentReviewParam.ENABLE_FORMAL_REVIEW_DECISION, false);
        InlineCommentMode inlineComments = InlineCommentMode
                .parse(params.get(AgentReviewParam.INLINE_COMMENTS.key())).orElse(InlineCommentMode.OFF);
        AgentReviewService.SeverityThresholds thresholds = new AgentReviewService.SeverityThresholds(
                integerParam(params, AgentReviewParam.BLOCKER_THRESHOLD),
                integerParam(params, AgentReviewParam.MEDIUM_THRESHOLD),
                integerParam(params, AgentReviewParam.LOW_THRESHOLD));

        context.requireActive("before running agentic review");

        AgentReviewService.ReviewResult reviewed = serviceFactory.create(bot)
                .reviewPullRequest(payload, enableFormalDecision, inlineComments, thresholds,
                        context.runId(), context.auditToolCallConsumer(), enableProgressComments,
                        AgentReviewLearningSettingsResolver.from(params));

        WorkflowResult result = switch (reviewed) {
            case POSTED -> WorkflowResult.success("Agentic review posted");
            case NO_DIFF -> WorkflowResult.skipped("No diff to review");
            // Generated and stored, but deliberately not posted. Not a failure: the stored review
            // stays available. A head that moved during the review cancels the run instead
            // (HeadMovedException), so it never ends here as a success-like skip.
            case SUPPRESSED -> WorkflowResult.skipped(
                    "Agentic review stored but not posted (suppressed or already published; "
                            + "see the review log for the reason)");
            case FAILED -> WorkflowResult.failed("Agentic review failed; no complete review was produced");
        };
        context.appendStep("agentic-review", result.summary());
        return result;
    }

    private WorkflowResult doClarification(PrWorkflowContext context, String userQuestion) {
        Bot bot = context.bot();
        context.requireActive("before running agentic clarification");

        Map<String, Object> params = resolveParams(bot);

        AgentReviewService.ReviewResult answered = serviceFactory.create(bot)
                .answerClarification(context.payload(), userQuestion,
                        boolParam(params, AgentReviewParam.ENABLE_PROGRESS_COMMENTS, false),
                        AgentReviewLearningSettingsResolver.from(params));

        WorkflowResult result = switch (answered) {
            case POSTED -> WorkflowResult.success("Clarification posted");
            case SUPPRESSED -> WorkflowResult.skipped("Clarification was not posted");
            case NO_DIFF -> WorkflowResult.skipped("No diff to answer clarification");
            case FAILED -> WorkflowResult.failed("No clarification produced");
        };
        context.appendStep("agentic-clarification", result.summary());
        return result;
    }

    private Map<String, Object> resolveParams(Bot bot) {
        if (bot.getWorkflowConfiguration() == null) return Map.of();
        return selectionService.resolveParams(bot.getWorkflowConfiguration().getId(), KEY);
    }

    private Integer integerParam(Map<String, Object> params, AgentReviewParam name) {
        Object raw = params.get(name.key());
        if (raw instanceof Number n) return n.intValue();
        if (raw == null) return null;
        try { return Integer.parseInt(raw.toString().trim()); }
        catch (NumberFormatException e) { return null; }
    }

    private boolean boolParam(Map<String, Object> params, AgentReviewParam name, boolean fallback) {
        Object raw = params.get(name.key());
        if (raw instanceof Boolean b) return b;
        if (raw == null) return fallback;
        String s = raw.toString().trim();
        return "true".equalsIgnoreCase(s) || "1".equals(s);
    }

}
