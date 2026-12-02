package org.remus.giteabot.prworkflow.cveimpact;

import org.remus.giteabot.admin.RepositoryPlatformFactory;
import org.remus.giteabot.notification.CommentAcknowledgement;
import org.remus.giteabot.prworkflow.PrWorkflowOrchestrator;
import org.remus.giteabot.prworkflow.PrWorkflowSlashCommandHandler;
import org.remus.giteabot.prworkflow.config.WorkflowSelectionService;
import org.springframework.stereotype.Service;

import java.util.Map;
import java.util.regex.Pattern;

/**
 * {@code @bot cve-impact}: re-runs the {@link CveImpactWorkflow} on a pull request. Stored scans of
 * unchanged base and head commits are reused, so a re-run after a restart does not dispatch the CI
 * job again when both reports already arrived. Ignored on bots without the workflow.
 */
@Service
public class CveImpactSlashCommandHandler extends PrWorkflowSlashCommandHandler {

    private static final Pattern COMMAND_PATTERN = Pattern.compile("(?im)(?:^|\\s)@\\S+\\s+cve-impact\\b");

    public CveImpactSlashCommandHandler(PrWorkflowOrchestrator orchestrator,
                                        WorkflowSelectionService selectionService,
                                        RepositoryPlatformFactory repositoryPlatformFactory,
                                        CommentAcknowledgement commentAcknowledgement) {
        super(orchestrator, selectionService, repositoryPlatformFactory, commentAcknowledgement,
                CveImpactWorkflow.KEY, "CVE impact");
    }

    @Override
    protected SlashCommand parse(String body) {
        return COMMAND_PATTERN.matcher(body).find() ? new SlashCommand("cve-impact", "", Map.of()) : null;
    }
}
