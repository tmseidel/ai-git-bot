package org.remus.giteabot.prworkflow.maintenance;

import org.remus.giteabot.admin.RepositoryPlatformFactory;
import org.remus.giteabot.notification.CommentAcknowledgement;
import org.remus.giteabot.prworkflow.PrWorkflowOrchestrator;
import org.remus.giteabot.prworkflow.PrWorkflowSlashCommandHandler;
import org.remus.giteabot.prworkflow.config.WorkflowSelectionService;
import org.springframework.stereotype.Service;

import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Detects and dispatches the commands of the {@link PrMaintenanceWorkflow}:
 * {@code @bot resolve-conflicts} (#703) and {@code @bot fix <finding-ref> [<finding-ref> …]}
 * (#723). The webhook dispatcher asks this handler before it routes a comment to an agent session,
 * so both commands work on pull requests the coding agent opened as well as on human ones.
 *
 * <p>{@code fix} only matches a strict list of review references ({@code O12-F3}, also
 * {@code O12} and {@code O12-A}, which the run refuses with a reply), separated by spaces or
 * commas, up to the end of the line; anything else ({@code @bot fix the typo}) is not this
 * command and keeps its ordinary routing.</p>
 */
@Service
public class PrMaintenanceSlashCommandHandler extends PrWorkflowSlashCommandHandler {

    static final String VERB = "resolve-conflicts";
    static final String FIX_VERB = "fix";

    private static final Pattern COMMAND_PATTERN = Pattern.compile(
            "(?im)(?:^|\\s)@\\S+\\s+" + VERB + "(?![\\w-])");

    private static final String REFERENCE = "O[1-9][0-9]{0,11}(?:-(?:F[1-9][0-9]{0,3}|A))?";
    private static final Pattern FIX_PATTERN = Pattern.compile(
            "(?im)(?:^|\\s)@\\S+[ \\t]+" + FIX_VERB + "[ \\t]+(" + REFERENCE + "(?:[ \\t]*[, \\t][ \\t]*"
                    + REFERENCE + ")*)[ \\t]*$");

    public PrMaintenanceSlashCommandHandler(PrWorkflowOrchestrator orchestrator,
                                            WorkflowSelectionService selectionService,
                                            RepositoryPlatformFactory repositoryPlatformFactory,
                                            CommentAcknowledgement commentAcknowledgement) {
        super(orchestrator, selectionService, repositoryPlatformFactory, commentAcknowledgement,
                PrMaintenanceWorkflow.KEY, "PR maintenance");
    }

    @Override
    protected SlashCommand parse(String body) {
        Matcher fix = FIX_PATTERN.matcher(body);
        if (fix.find()) {
            Set<String> references = new LinkedHashSet<>();
            for (String reference : fix.group(1).split("[,\\s]+")) {
                if (!reference.isBlank()) {
                    references.add(reference.toUpperCase(Locale.ROOT));
                }
            }
            String list = String.join(" ", references);
            return new SlashCommand(FIX_VERB, list, Map.of(PrMaintenanceWorkflow.HINT_FINDINGS, list));
        }
        return COMMAND_PATTERN.matcher(body).find() ? new SlashCommand(VERB, "", Map.of()) : null;
    }
}
