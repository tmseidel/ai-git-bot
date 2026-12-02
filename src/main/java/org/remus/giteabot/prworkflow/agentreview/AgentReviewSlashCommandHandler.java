package org.remus.giteabot.prworkflow.agentreview;

import org.remus.giteabot.admin.RepositoryPlatformFactory;
import org.remus.giteabot.notification.CommentAcknowledgement;
import org.remus.giteabot.prworkflow.PrWorkflowOrchestrator;
import org.remus.giteabot.prworkflow.PrWorkflowSlashCommandHandler;
import org.remus.giteabot.prworkflow.config.WorkflowSelectionService;
import org.remus.giteabot.prworkflow.model.PrWorkflowContext;
import org.springframework.stereotype.Service;

import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Detects and dispatches the {@code @bot clarify <question>} slash command
 * for the {@link AgentReviewWorkflow}, threading the question as the
 * {@link PrWorkflowContext#HINT_AGENTIC_REVIEW_CLARIFICATION} hint. Any freeform
 * {@code @bot <text>} that no other handler consumed is also caught as a
 * fallback (interpreted as a clarification request), but only when the
 * agentic-review workflow is enabled on the bot's configuration. The shared
 * flow lives in {@link PrWorkflowSlashCommandHandler}.
 */
@Service
public class AgentReviewSlashCommandHandler extends PrWorkflowSlashCommandHandler {

    /** Matches {@code @bot clarify <question>} — group 1 captures the question. */
    private static final Pattern CLARIFY_PATTERN = Pattern.compile(
            "(?im)(?:^|\\s)@\\S+\\s+clarify\\b\\s*(.*)$");

    /**
     * Fallback: any {@code @bot <text>} not caught by other handlers.
     * Group 1 captures the trailing text.
     */
    private static final Pattern ANY_MENTION_PATTERN = Pattern.compile(
            "(?im)(?:^|\\s)@\\S+\\s+(.*)$");

    public AgentReviewSlashCommandHandler(PrWorkflowOrchestrator orchestrator,
                                          WorkflowSelectionService selectionService,
                                          RepositoryPlatformFactory repositoryPlatformFactory,
                                          CommentAcknowledgement commentAcknowledgement) {
        super(orchestrator, selectionService, repositoryPlatformFactory, commentAcknowledgement,
                AgentReviewWorkflow.KEY, "agentic review");
    }

    @Override
    protected SlashCommand parse(String body) {
        // Primary: @bot clarify <question>; fallback: any @bot <text> not caught by other handlers.
        Matcher matcher = CLARIFY_PATTERN.matcher(body);
        if (!matcher.find()) {
            matcher = ANY_MENTION_PATTERN.matcher(body);
            if (!matcher.find()) {
                return null;
            }
        }
        String question = trimmedGroup(matcher, 1);
        if (question.isBlank()) {
            return null; // blank clarify — let other handlers or fallback proceed
        }
        return new SlashCommand("clarify", question,
                Map.of(PrWorkflowContext.HINT_AGENTIC_REVIEW_CLARIFICATION, question));
    }
}
