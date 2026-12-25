package org.remus.giteabot.prworkflow;

import org.remus.giteabot.admin.RepositoryPlatformFactory;
import org.remus.giteabot.admin.entity.Bot;
import org.remus.giteabot.config.BotLanguages;
import org.remus.giteabot.event.model.WebhookPayload;
import org.remus.giteabot.notification.CommentAcknowledgement;
import org.remus.giteabot.prworkflow.config.WorkflowSelectionService;
import org.remus.giteabot.repository.RepositoryApiClient;
import org.remus.giteabot.util.TextSupport;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Map;
import java.util.regex.Matcher;

/**
 * Base of the PR-workflow slash-command handlers ({@code @bot <verb> [text]} on a pull request).
 *
 * <p>{@link #tryHandle} is the shared flow: a subclass only {@link #parse parses} the comment into
 * a {@link SlashCommand}. When the bot has the workflow enabled, the handler acknowledges the
 * comment with a 👀 reaction, hydrates the PR details when the webhook payload only carries an
 * issue block (GitHub {@code issue_comment} events lack the {@code pull_request} object), then
 * runs the workflow through the {@link PrWorkflowOrchestrator} with the command's hints. A dispatch
 * failure is logged and reported on the PR as an "Internal error" comment; a cancelled run is not a
 * failure and leaves no comment from here. A command for a workflow
 * the bot does not have enabled is ignored ({@code false}), so the regular comment handling still
 * runs.</p>
 */
public abstract class PrWorkflowSlashCommandHandler {

    private static final int MAX_LOGGED_ARGUMENT_CHARS = 80;
    private static final int MAX_REPORTED_ERROR_CHARS = 1500;

    /** Logger of the concrete handler, so log lines keep their handler category. */
    protected final Logger log = LoggerFactory.getLogger(getClass());

    private final PrWorkflowOrchestrator orchestrator;
    private final WorkflowSelectionService selectionService;
    private final RepositoryPlatformFactory repositoryPlatformFactory;
    private final CommentAcknowledgement commentAcknowledgement;
    private final String workflowKey;
    private final String workflowName;

    /**
     * @param workflowKey  key of the workflow the command runs
     * @param workflowName human-readable workflow name used in the internal-error comment
     */
    protected PrWorkflowSlashCommandHandler(PrWorkflowOrchestrator orchestrator,
                                            WorkflowSelectionService selectionService,
                                            RepositoryPlatformFactory repositoryPlatformFactory,
                                            CommentAcknowledgement commentAcknowledgement,
                                            String workflowKey,
                                            String workflowName) {
        this.orchestrator = orchestrator;
        this.selectionService = selectionService;
        this.repositoryPlatformFactory = repositoryPlatformFactory;
        this.commentAcknowledgement = commentAcknowledgement;
        this.workflowKey = workflowKey;
        this.workflowName = workflowName;
    }

    /**
     * A recognised slash command.
     *
     * @param verb     the command as the user should see it in a reply, e.g. {@code rerun-tests}
     * @param argument the free text after the verb ({@code ""} when there is none); only logged
     * @param hints    the context hints the workflow run receives
     */
    protected record SlashCommand(String verb, String argument, Map<String, String> hints) {
        public SlashCommand {
            argument = TextSupport.nullToEmpty(argument);
            hints = hints == null ? Map.of() : Map.copyOf(hints);
        }
    }

    /**
     * Parses a non-blank comment body.
     *
     * @return the command, or {@code null} when the comment is not this handler's command
     */
    protected abstract SlashCommand parse(String body);

    /**
     * @return {@code true} when the comment was recognised as this handler's command and
     *         dispatched (regardless of the dispatched run's outcome); {@code false} when the
     *         comment is something else, or the workflow is not enabled, and the caller must
     *         continue with its default handling.
     */
    public boolean tryHandle(Bot bot, WebhookPayload payload) {
        if (bot == null || payload == null || payload.getComment() == null) {
            return false;
        }
        String body = payload.getComment().getBody();
        if (body == null || body.isBlank()) {
            return false;
        }
        SlashCommand command = parse(body);
        if (command == null) {
            return false;
        }
        if (!PrWorkflowOrchestrator.isWorkflowEnabled(bot, workflowKey, selectionService)) {
            log.info("[Bot '{}'] slash command '{}' ignored — workflow '{}' not enabled",
                    bot.getName(), command.verb(), workflowKey);
            return false;
        }

        // Acknowledge immediately: the workflow run can take several minutes.
        commentAcknowledgement.acknowledge(bot, payload);
        log.info("[Bot '{}'] slash command '{}' detected (argument='{}'), dispatching {} workflow",
                bot.getName(), command.verb(),
                TextSupport.abbreviate(command.argument(), MAX_LOGGED_ARGUMENT_CHARS), workflowKey);
        try {
            // The downstream workflow needs head ref / SHA / base, so hydrate them now from the
            // provider API while we are still on the synchronous webhook thread.
            PrPayloadHydrator.hydrate(payload, () -> repositoryPlatformFactory.getApiClient(bot.getGitIntegration()));
            orchestrator.run(bot, payload, workflowKey, command.hints());
        } catch (WorkflowCancelledException cancelled) {
            // A cancelled run — an operator stopped it on the Workflow runs page (#764), or the
            // application is shutting down — is not a dispatch failure; the orchestrator notes the
            // cancellation on the pull request itself.
            log.info("[Bot '{}'] slash command '{}' stopped: {}",
                    bot.getName(), command.verb(), cancelled.getMessage());
        } catch (RuntimeException e) {
            log.warn("[Bot '{}'] slash command '{}' dispatch failed: {}",
                    bot.getName(), command.verb(), e.getMessage(), e);
            postInternalErrorComment(bot, payload, command.verb(), e);
        }
        return true;
    }

    /**
     * Posts a best-effort comment on the PR informing the operator that an internal error
     * prevented the slash command from being dispatched. Swallows any follow-up exception —
     * failing to post the notice must never propagate to the webhook caller.
     */
    private void postInternalErrorComment(Bot bot, WebhookPayload payload, String verb, Throwable error) {
        if (payload.getRepository() == null || payload.getRepository().getOwner() == null) {
            return;
        }
        Long prNumber = PrPayloadHydrator.resolvePrNumber(payload);
        if (prNumber == null) {
            return;
        }
        String owner = payload.getRepository().getOwner().getLogin();
        String repo = payload.getRepository().getName();
        String reason = error.getClass().getSimpleName();
        // In the bot's response language (#687); the command and the exception name stay as they are.
        String language = bot.getLanguage();
        String body = "⚠️ " + BotLanguages.text(language, "prWorkflow.command.internalError",
                "`@bot " + verb + "`") + "\n\n"
                + BotLanguages.text(language, "prWorkflow.command.dispatchFailed", workflowName)
                + "\n\n"
                + "```\n" + TextSupport.abbreviate(reason, MAX_REPORTED_ERROR_CHARS) + "\n```\n\n"
                + "_" + BotLanguages.text(language, "prWorkflow.command.checkLogs") + "_";
        try {
            RepositoryApiClient client = repositoryPlatformFactory.getApiClient(bot.getGitIntegration());
            client.postPullRequestComment(owner, repo, prNumber, body);
        } catch (RuntimeException postError) {
            log.warn("[Bot '{}'] Failed to post internal-error comment on PR #{}: {}",
                    bot.getName(), prNumber, postError.getMessage());
        }
    }

    /** The trimmed text of {@code group}, or {@code ""} when the group did not participate. */
    protected static String trimmedGroup(Matcher matcher, int group) {
        return matcher.group(group) == null ? "" : matcher.group(group).trim();
    }
}
