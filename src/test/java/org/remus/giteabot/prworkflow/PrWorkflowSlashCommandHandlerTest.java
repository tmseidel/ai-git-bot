package org.remus.giteabot.prworkflow;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.remus.giteabot.admin.RepositoryPlatformFactory;
import org.remus.giteabot.admin.entity.Bot;
import org.remus.giteabot.config.BotLanguages;
import org.remus.giteabot.event.model.WebhookPayload;
import org.remus.giteabot.notification.CommentAcknowledgement;
import org.remus.giteabot.prworkflow.config.WorkflowSelectionService;
import org.remus.giteabot.prworkflow.config.entity.WorkflowConfiguration;
import org.remus.giteabot.repository.RepositoryApiClient;
import org.remus.giteabot.repository.model.CommentId;
import org.remus.giteabot.workflowrun.WorkflowRunCancelledException;

import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.remus.giteabot.event.WebhookPayloads.commentPayload;

class PrWorkflowSlashCommandHandlerTest {

    private static final String KEY = "demo-workflow";

    /** Minimal handler: {@code @bot demo [text]}. */
    static final class DemoHandler extends PrWorkflowSlashCommandHandler {
        private static final Pattern PATTERN = Pattern.compile("(?im)(?:^|\\s)@\\S+\\s+demo\\b\\s*(.*)$");

        DemoHandler(PrWorkflowOrchestrator orchestrator, WorkflowSelectionService selectionService,
                    RepositoryPlatformFactory factory) {
            super(orchestrator, selectionService, factory, new CommentAcknowledgement(factory), KEY, "demo");
        }

        @Override
        protected SlashCommand parse(String body) {
            Matcher matcher = PATTERN.matcher(body);
            return matcher.find()
                    ? new SlashCommand("demo", trimmedGroup(matcher, 1), Map.of("text", trimmedGroup(matcher, 1)))
                    : null;
        }
    }

    private final PrWorkflowOrchestrator orchestrator = mock(PrWorkflowOrchestrator.class);
    private final WorkflowSelectionService selectionService = mock(WorkflowSelectionService.class);
    private final RepositoryPlatformFactory factory = mock(RepositoryPlatformFactory.class);
    private final RepositoryApiClient client = mock(RepositoryApiClient.class);
    private final DemoHandler handler = new DemoHandler(orchestrator, selectionService, factory);
    private Bot bot;

    @BeforeEach
    void setUp() {
        when(factory.getApiClient(any())).thenReturn(client);
        WorkflowConfiguration configuration = new WorkflowConfiguration();
        configuration.setId(7L);
        bot = new Bot();
        bot.setName("ai-bot");
        bot.setWorkflowConfiguration(configuration);
        when(selectionService.enabledWorkflowKeys(7L)).thenReturn(List.of(KEY));
    }

    private static WebhookPayload prComment(String body) {
        WebhookPayload payload = commentPayload(body, CommentId.NumericCommentId.of(5L), "acme", "repo");
        WebhookPayload.PullRequest pullRequest = new WebhookPayload.PullRequest();
        pullRequest.setNumber(42L);
        payload.setPullRequest(pullRequest);
        return payload;
    }

    @Test
    void recognisedCommand_isAcknowledgedAndDispatchedWithItsHints() {
        WebhookPayload payload = prComment("@ai-bot demo  some text ");

        assertThat(handler.tryHandle(bot, payload)).isTrue();

        verify(client).addReaction("acme", "repo", CommentId.NumericCommentId.of(5L), "eyes");
        verify(orchestrator).run(bot, payload, KEY, Map.of("text", "some text"));
        verify(client, never()).postPullRequestComment(anyString(), anyString(), anyLong(), anyString());
    }

    @Test
    void nullBlankOrForeignComments_areNotHandled() {
        WebhookPayload blank = prComment("   ");
        WebhookPayload foreign = prComment("@ai-bot something else");
        WebhookPayload noComment = prComment("x");
        noComment.setComment(null);

        assertThat(handler.tryHandle(null, foreign)).isFalse();
        assertThat(handler.tryHandle(bot, null)).isFalse();
        assertThat(handler.tryHandle(bot, noComment)).isFalse();
        assertThat(handler.tryHandle(bot, blank)).isFalse();
        assertThat(handler.tryHandle(bot, foreign)).isFalse();
        verifyNoInteractions(orchestrator, client);
    }

    @Test
    void disabledWorkflow_isNotHandledAndNotAcknowledged() {
        when(selectionService.enabledWorkflowKeys(7L)).thenReturn(List.of("review"));

        assertThat(handler.tryHandle(bot, prComment("@ai-bot demo"))).isFalse();

        verifyNoInteractions(orchestrator, client);
    }

    @Test
    void dispatchFailure_isReportedOnThePullRequest() {
        WebhookPayload payload = prComment("@ai-bot demo");
        doThrow(new IllegalStateException("queue full")).when(orchestrator).run(any(), any(), any(), any());

        assertThat(handler.tryHandle(bot, payload)).isTrue();

        ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
        verify(client).postPullRequestComment(eq("acme"), eq("repo"), eq(42L), body.capture());
        assertThat(body.getValue())
                .startsWith("⚠️ **Internal error** while handling `@bot demo`.")
                .contains("could not dispatch the demo workflow")
                .doesNotContain("queue full")
                .contains("IllegalStateException");

    }

    @Test
    void dispatchFailure_isReportedInTheBotLanguage() {
        bot.setLanguage("pl");
        doThrow(new IllegalStateException("queue full")).when(orchestrator).run(any(), any(), any(), any());

        assertThat(handler.tryHandle(bot, prComment("@ai-bot demo"))).isTrue();

        ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
        verify(client).postPullRequestComment(eq("acme"), eq("repo"), eq(42L), body.capture());
        assertThat(body.getValue())
                .startsWith("⚠️ " + BotLanguages.text("pl", "prWorkflow.command.internalError",
                        "`@bot demo`"))
                .contains(BotLanguages.text("pl", "prWorkflow.command.dispatchFailed", "demo"))
                .contains("IllegalStateException")
                .doesNotContain("Internal error")
                .doesNotContain("queue full");
    }

    @Test
    void cancelledRun_isNotReportedAsADispatchFailure() {
        WebhookPayload payload = prComment("@ai-bot demo");
        for (WorkflowCancelledException cancelled : List.of(
                new WorkflowCancelledException("interrupted while waiting for the AI slot"),
                new WorkflowRunCancelledException(7L))) {
            doThrow(cancelled).when(orchestrator).run(any(), any(), any(), any());

            assertThat(handler.tryHandle(bot, payload)).isTrue();

            verify(client, never()).postPullRequestComment(anyString(), anyString(), anyLong(), anyString());
        }
    }

    @Test
    void failingErrorComment_isSwallowed() {
        doThrow(new IllegalStateException("queue full")).when(orchestrator).run(any(), any(), any(), any());
        when(client.postPullRequestComment(anyString(), anyString(), anyLong(), anyString()))
                .thenThrow(new IllegalStateException("api down"));

        assertThat(handler.tryHandle(bot, prComment("@ai-bot demo"))).isTrue();
    }
}
