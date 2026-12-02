package org.remus.giteabot.prworkflow.readmesync;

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
 * Detects and dispatches the {@code @bot regenerate-readme [instruction]} slash
 * command for the {@link ReadmeSyncWorkflow}, threading any trailing free text as
 * the {@link PrWorkflowContext#HINT_README_SYNC_GUIDANCE} hint. The shared flow
 * lives in {@link PrWorkflowSlashCommandHandler}.
 */
@Service
public class ReadmeSyncSlashCommandHandler extends PrWorkflowSlashCommandHandler {

    private static final Pattern COMMAND_PATTERN = Pattern.compile(
            "(?im)(?:^|\\s)@\\S+\\s+regenerate-readme\\b\\s*(.*)$");

    public ReadmeSyncSlashCommandHandler(PrWorkflowOrchestrator orchestrator,
                                         WorkflowSelectionService selectionService,
                                         RepositoryPlatformFactory repositoryPlatformFactory,
                                         CommentAcknowledgement commentAcknowledgement) {
        super(orchestrator, selectionService, repositoryPlatformFactory, commentAcknowledgement,
                ReadmeSyncWorkflow.KEY, "README sync");
    }

    @Override
    protected SlashCommand parse(String body) {
        Matcher matcher = COMMAND_PATTERN.matcher(body);
        if (!matcher.find()) {
            return null;
        }
        String guidance = trimmedGroup(matcher, 1);
        Map<String, String> hints = guidance.isBlank()
                ? Map.of()
                : Map.of(PrWorkflowContext.HINT_README_SYNC_GUIDANCE, guidance);
        return new SlashCommand("regenerate-readme", guidance, hints);
    }
}
