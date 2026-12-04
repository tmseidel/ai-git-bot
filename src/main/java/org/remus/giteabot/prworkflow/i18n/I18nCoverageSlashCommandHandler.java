package org.remus.giteabot.prworkflow.i18n;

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
 * Detects and dispatches the {@code @bot regenerate-i18n [instruction]} slash
 * command for the {@link I18nCoverageWorkflow}, threading any trailing free text
 * as the {@link PrWorkflowContext#HINT_I18N_COVERAGE_GUIDANCE} hint — extra
 * guidance for the LLM-generated translations. The shared flow lives in
 * {@link PrWorkflowSlashCommandHandler}.
 */
@Service
public class I18nCoverageSlashCommandHandler extends PrWorkflowSlashCommandHandler {

    private static final Pattern COMMAND_PATTERN = Pattern.compile(
            "(?im)(?:^|\\s)@\\S+\\s+regenerate-i18n\\b\\s*(.*)$");

    public I18nCoverageSlashCommandHandler(PrWorkflowOrchestrator orchestrator,
                                           WorkflowSelectionService selectionService,
                                           RepositoryPlatformFactory repositoryPlatformFactory,
                                           CommentAcknowledgement commentAcknowledgement) {
        super(orchestrator, selectionService, repositoryPlatformFactory, commentAcknowledgement,
                I18nCoverageWorkflow.KEY, "i18n coverage");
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
                : Map.of(PrWorkflowContext.HINT_I18N_COVERAGE_GUIDANCE, guidance);
        return new SlashCommand("regenerate-i18n", guidance, hints);
    }
}
