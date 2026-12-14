package org.remus.giteabot.agent;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.ArgumentCaptor;
import org.remus.giteabot.config.BotLanguages;
import org.remus.giteabot.repository.RepositoryApiClient;

import static org.assertj.core.api.Assertions.assertThat;

import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class AgentErrorNotificationServiceTest {

    @Mock
    private RepositoryApiClient repositoryClient;

    @Test
    void postInternalErrorComment_sanitizesErrorMessage() {
        AgentErrorNotificationService service = new AgentErrorNotificationService(repositoryClient);

        service.postInternalErrorComment("owner", "repo", 42L,
                "AI Agent", "Please try again.",
                new RuntimeException("bad `message`\nwith details\rhere"));

        verify(repositoryClient).postIssueComment(eq("owner"), eq("repo"), eq(42L),
                contains("I hit an internal error while processing this request: `bad 'message' with details here`"));
    }

    @Test
    void postInternalErrorComment_usesFallbackForMissingMessage() {
        AgentErrorNotificationService service = new AgentErrorNotificationService(repositoryClient);

        service.postInternalErrorComment("owner", "repo", 42L,
                "AI Technical Writer", "Please try again.",
                new RuntimeException((String) null));

        verify(repositoryClient).postIssueComment(eq("owner"), eq("repo"), eq(42L),
                contains("`unknown internal error`"));
    }

    @Test
    void postInternalErrorComment_botWithResponseLanguage_usesLocalizedFallbackForMissingMessage() {
        AgentErrorNotificationService service = new AgentErrorNotificationService(repositoryClient, "pl");

        service.postInternalErrorComment("owner", "repo", 42L,
                "AI Agent", "retry", new RuntimeException((String) null));

        ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
        verify(repositoryClient).postIssueComment(eq("owner"), eq("repo"), eq(42L), body.capture());
        assertThat(body.getValue())
                .contains("`" + BotLanguages.text("pl", "notice.agentError.unknownError") + "`")
                .doesNotContain("unknown internal error");
    }

    @Test
    void postInternalErrorComment_botWithResponseLanguage_writesTheNoticeInThatLanguage() {
        AgentErrorNotificationService service = new AgentErrorNotificationService(repositoryClient, "pl");

        service.postInternalErrorComment("owner", "repo", 42L,
                "AI Agent", BotLanguages.text("pl", "notice.agentError.retryWithDetails"),
                new RuntimeException("HTTP 500"));

        ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
        verify(repositoryClient).postIssueComment(eq("owner"), eq("repo"), eq(42L), body.capture());
        assertThat(body.getValue())
                .isEqualTo("⚠️ " + BotLanguages.text("pl", "notice.agentError.internalError",
                        "**AI Agent**", "`HTTP 500`") + "\n\n"
                        + BotLanguages.text("pl", "notice.agentError.retryWithDetails"))
                .doesNotContain("I hit an internal error", "Please try again");
    }
}
