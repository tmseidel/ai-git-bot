package org.remus.giteabot.agent;

import lombok.extern.slf4j.Slf4j;
import org.remus.giteabot.config.BotLanguages;
import org.remus.giteabot.repository.RepositoryApiClient;

@Slf4j
public class AgentErrorNotificationService {

    private final RepositoryApiClient repositoryClient;
    /** The bot's response language (#688); {@code null} writes the notice in English. */
    private final String language;

    public AgentErrorNotificationService(RepositoryApiClient repositoryClient) {
        this(repositoryClient, null);
    }

    public AgentErrorNotificationService(RepositoryApiClient repositoryClient, String language) {
        this.repositoryClient = repositoryClient;
        this.language = language;
    }

    /**
     * Posts the internal-error notice in the bot's response language. The agent's name and the
     * error message stay as they are; {@code retryGuidance} is expected in that language already.
     */
    public void postInternalErrorComment(String owner, String repo, Long issueNumber,
                                         String agentDisplayName, String retryGuidance,
                                         Exception exception) {
        try {
            repositoryClient.postIssueComment(owner, repo, issueNumber,
                    "⚠️ " + BotLanguages.text(language, "notice.agentError.internalError",
                            "**" + agentDisplayName + "**", "`" + sanitizeErrorMessage(exception) + "`")
                            + "\n\n"
                            + retryGuidance);
        } catch (Exception commentException) {
            log.error("Failed to post internal error comment on issue #{} in {}/{}: {}",
                    issueNumber, owner, repo, commentException.getMessage(), commentException);
        }
    }

    String sanitizeErrorMessage(Exception exception) {
        if (exception == null || exception.getMessage() == null || exception.getMessage().isBlank()) {
            return BotLanguages.text(language, "notice.agentError.unknownError");
        }
        return exception.getMessage()
                .replace('`', '\'')
                .replace('\n', ' ')
                .replace('\r', ' ')
                .strip();
    }
}

