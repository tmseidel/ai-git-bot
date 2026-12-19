package org.remus.giteabot.mcpserver.model;

import com.fasterxml.jackson.annotation.JsonInclude;
import org.remus.giteabot.ai.model.TriggerKind;
import org.remus.giteabot.util.TextSupport;
import org.remus.giteabot.workflowrun.entity.WorkflowRun;
import org.remus.giteabot.workflowrun.model.RunStatus;
import org.remus.giteabot.workflowrun.model.RunView;

import java.time.Instant;

/** One workflow run as a compact row: labels, counters and an error summary, no bodies. */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record RunSummary(Long id,
                         String type,
                         RunStatus state,
                         Long botId,
                         String bot,
                         String project,
                         TriggerKind trigger,
                         Long number,
                         Instant started,
                         Instant ended,
                         long durationMs,
                         Long queuedMs,
                         long rounds,
                         long inputTokens,
                         long outputTokens,
                         long cacheWriteTokens,
                         long cacheReadTokens,
                         long modelMs,
                         long toolCalls,
                         long failedToolCalls,
                         long toolMs,
                         Boolean roundLimitReached,
                         Boolean outputTruncated,
                         String error) {

    /** Error messages in summaries are cut here. */
    public static final int SUMMARY_LENGTH = 200;

    public static RunSummary of(RunView view) {
        WorkflowRun run = view.run();
        return new RunSummary(run.getId(), run.getWorkflowType(), run.getState(), run.getBotId(), run.getBotName(),
                run.getRepoOwner() == null ? null : run.getRepoOwner() + "/" + run.getRepoName(),
                run.getTriggerKind(), run.getTriggerNumber(), run.getStartedAt(), run.getEndedAt(),
                view.durationMs(), view.queuedMs() > 0 ? view.queuedMs() : null, view.rounds(),
                view.inputTokens(), view.outputTokens(), view.cacheCreationInputTokens(),
                view.cacheReadInputTokens(), view.modelTimeMs(), view.toolCalls(), view.failedToolCalls(),
                view.toolTimeMs(), run.isRoundLimitReached() ? true : null, view.outputTruncated() ? true : null,
                summary(run.getErrorMessage()));
    }

    /** The first line of an error message, cut at {@link #SUMMARY_LENGTH}. */
    static String summary(String error) {
        return TextSupport.abbreviate(TextSupport.firstLine(error), SUMMARY_LENGTH);
    }
}
