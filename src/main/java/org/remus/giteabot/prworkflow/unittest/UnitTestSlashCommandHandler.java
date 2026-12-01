package org.remus.giteabot.prworkflow.unittest;

import org.remus.giteabot.admin.RepositoryPlatformFactory;
import org.remus.giteabot.notification.CommentAcknowledgement;
import org.remus.giteabot.prworkflow.PrWorkflowOrchestrator;
import org.remus.giteabot.prworkflow.PrWorkflowSlashCommandHandler;
import org.remus.giteabot.prworkflow.config.WorkflowSelectionService;
import org.springframework.stereotype.Service;

import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Detects and dispatches the {@code @bot generate-tests} /
 * {@code @bot rerun-unit-tests} slash commands for the {@link UnitTestWorkflow}.
 * The shared flow lives in {@link PrWorkflowSlashCommandHandler}.
 */
@Service
public class UnitTestSlashCommandHandler extends PrWorkflowSlashCommandHandler {

    private static final Pattern COMMAND_PATTERN = Pattern.compile(
            "(?im)(?:^|\\s)@\\S+\\s+(generate-tests?|rerun-unit-tests?)\\b\\s*(.*)$");

    public UnitTestSlashCommandHandler(PrWorkflowOrchestrator orchestrator,
                                       WorkflowSelectionService selectionService,
                                       RepositoryPlatformFactory repositoryPlatformFactory,
                                       CommentAcknowledgement commentAcknowledgement) {
        super(orchestrator, selectionService, repositoryPlatformFactory, commentAcknowledgement,
                UnitTestWorkflow.KEY, "unit-test");
    }

    @Override
    protected SlashCommand parse(String body) {
        Matcher matcher = COMMAND_PATTERN.matcher(body);
        if (!matcher.find()) {
            return null;
        }
        String verb = matcher.group(1).toLowerCase(Locale.ROOT);
        return new SlashCommand(verb, trimmedGroup(matcher, 2), Map.of());
    }
}
