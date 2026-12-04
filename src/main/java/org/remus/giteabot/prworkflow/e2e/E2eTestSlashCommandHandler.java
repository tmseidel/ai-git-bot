package org.remus.giteabot.prworkflow.e2e;

import org.remus.giteabot.admin.RepositoryPlatformFactory;
import org.remus.giteabot.admin.entity.Bot;
import org.remus.giteabot.notification.CommentAcknowledgement;
import org.remus.giteabot.prworkflow.PrWorkflowOrchestrator;
import org.remus.giteabot.prworkflow.PrWorkflowSlashCommandHandler;
import org.remus.giteabot.prworkflow.config.WorkflowSelectionService;
import org.remus.giteabot.prworkflow.e2e.entity.PrTestSuite;
import org.remus.giteabot.prworkflow.model.PrWorkflowContext;
import org.springframework.stereotype.Service;

import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Detects and acts on the slash commands an operator can post on a pull-request
 * to interact with the {@link E2ETestWorkflow}:
 *
 * <ul>
 *   <li>{@code @bot rerun-tests} – re-run the existing test files of the last
 *       {@link PrTestSuite}, skipping planner and author
 *       ({@link PrWorkflowContext#HINT_RERUN_ONLY}).</li>
 *   <li>{@code @bot regenerate-tests [feedback...]} – re-trigger the full
 *       workflow; the optional feedback goes to the planner
 *       ({@link PrWorkflowContext#HINT_E2E_FEEDBACK}).</li>
 * </ul>
 *
 * <p>The shared flow lives in {@link PrWorkflowSlashCommandHandler}.</p>
 */
@Service
public class E2eTestSlashCommandHandler extends PrWorkflowSlashCommandHandler {

    /**
     * Permissive matcher: allows the bot mention to be the literal
     * {@code @bot} marker OR any actual bot alias (configured per bot via
     * {@link Bot#getName()}), followed by either {@code rerun-tests} or
     * {@code regenerate-tests} as the first whitespace-delimited token.
     * The trailing {@code s} is optional so that common typos like
     * {@code rerun-test} / {@code regenerate-test} (singular) are also
     * accepted. Any trailing text after the verb is captured as
     * feedback (group 2).
     */
    private static final Pattern COMMAND_PATTERN = Pattern.compile(
            "(?im)(?:^|\\s)@\\S+\\s+(rerun-tests?|regenerate-tests?)\\b\\s*(.*)$");

    public E2eTestSlashCommandHandler(PrWorkflowOrchestrator orchestrator,
                                      WorkflowSelectionService selectionService,
                                      RepositoryPlatformFactory repositoryPlatformFactory,
                                      CommentAcknowledgement commentAcknowledgement) {
        super(orchestrator, selectionService, repositoryPlatformFactory, commentAcknowledgement,
                E2ETestWorkflow.KEY, "E2E");
    }

    @Override
    protected SlashCommand parse(String body) {
        Matcher matcher = COMMAND_PATTERN.matcher(body);
        if (!matcher.find()) {
            return null;
        }
        String verb = matcher.group(1).toLowerCase(Locale.ROOT);
        String feedback = trimmedGroup(matcher, 2);
        return new SlashCommand(verb, feedback, hints(verb, feedback));
    }

    private static Map<String, String> hints(String verb, String feedback) {
        // verb is already lower-cased; accept both singular ("rerun-test") and
        // plural ("rerun-tests") forms — same for regenerate-test(s).
        if (verb.startsWith("rerun-test")) {
            // Skip Planner+Author; re-run the existing test files from the last suite.
            return Map.of(PrWorkflowContext.HINT_RERUN_ONLY, "true");
        }
        // regenerate-test(s): full flow. Optionally pass operator feedback to the planner.
        return feedback.isBlank()
                ? Map.of()
                : Map.of(PrWorkflowContext.HINT_E2E_FEEDBACK, feedback);
    }
}
