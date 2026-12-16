package org.remus.giteabot.prworkflow.maintenance;

import org.remus.giteabot.admin.RepositoryPlatformFactory;
import org.remus.giteabot.notification.CommentAcknowledgement;
import org.remus.giteabot.prworkflow.PrWorkflowOrchestrator;
import org.remus.giteabot.prworkflow.PrWorkflowSlashCommandHandler;
import org.remus.giteabot.prworkflow.config.WorkflowSelectionService;
import org.springframework.stereotype.Service;

import java.util.Map;
import java.util.regex.Pattern;

/**
 * Detects and dispatches {@code @bot resolve-conflicts} for the {@link PrMaintenanceWorkflow}. The
 * webhook dispatcher asks this handler before it routes a comment to an agent session, so the
 * command works on pull requests the coding agent opened as well as on human ones.
 */
@Service
public class PrMaintenanceSlashCommandHandler extends PrWorkflowSlashCommandHandler {

    static final String VERB = "resolve-conflicts";

    private static final Pattern COMMAND_PATTERN = Pattern.compile(
            "(?im)(?:^|\\s)@\\S+\\s+" + VERB + "(?![\\w-])");

    public PrMaintenanceSlashCommandHandler(PrWorkflowOrchestrator orchestrator,
                                            WorkflowSelectionService selectionService,
                                            RepositoryPlatformFactory repositoryPlatformFactory,
                                            CommentAcknowledgement commentAcknowledgement) {
        super(orchestrator, selectionService, repositoryPlatformFactory, commentAcknowledgement,
                PrMaintenanceWorkflow.KEY, "PR maintenance");
    }

    @Override
    protected SlashCommand parse(String body) {
        return COMMAND_PATTERN.matcher(body).find() ? new SlashCommand(VERB, "", Map.of()) : null;
    }
}
