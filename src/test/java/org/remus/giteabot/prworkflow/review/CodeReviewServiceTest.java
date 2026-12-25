package org.remus.giteabot.prworkflow.review;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.remus.giteabot.ai.model.ChatTurn;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.remus.giteabot.ai.AiClient;
import org.remus.giteabot.ai.model.AiMessage;
import org.remus.giteabot.ai.model.StopReason;
import org.remus.giteabot.config.BotLanguages;
import org.remus.giteabot.config.ReviewConfigProperties;
import org.remus.giteabot.event.model.WebhookPayload;
import org.remus.giteabot.repository.RepositoryApiClient;
import org.remus.giteabot.repository.gitea.model.GiteaReview;
import org.remus.giteabot.repository.gitea.model.GiteaReviewComment;
import org.remus.giteabot.repository.model.CommentId;
import org.remus.giteabot.repository.model.PostReviewAction;
import org.remus.giteabot.repository.model.RepositoryUser;
import org.remus.giteabot.session.SessionService;
import org.remus.giteabot.session.entity.ReviewSession;

import java.util.List;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class CodeReviewServiceTest {

    @Mock
    private RepositoryApiClient repositoryClient;

    @Mock
    private AiClient aiClient;

    @Mock
    private SessionService sessionService;

    @Mock
    private TaskSuggestionClient taskSuggestionClient;

    private static final String TEST_PROMPT = "test prompt";
    private static final String SESSION_PROMPT_KEY = "system-prompt:1";
    /** The English texts a bot without a response language posts, byte for byte. */
    private static final String EMPTY_REVIEW = "⚠️ *The review feedback was empty or could not be generated.*";
    private static final String TOKEN_BUDGET_HINT = "_The model used its entire token budget without producing visible "
            + "output (typical for reasoning models). Increase the max tokens setting of this AI integration._";

    /** The account the bot's integration authenticates as, whatever the owner. */
    private static final Function<String, RepositoryUser> BOT_ACCOUNT =
            owner -> new RepositoryUser("1", "ai_bot", null, null, null);

    private CodeReviewService codeReviewService;

    @BeforeEach
    void setUp() {
        codeReviewService = new CodeReviewService(repositoryClient, aiClient,
                sessionService, BOT_ACCOUNT, new ReviewConfigProperties(), SESSION_PROMPT_KEY, TEST_PROMPT,
                120000, 8, 60000, "", null);
    }

    @Test
    void reviewPullRequest_postsReview() {
        WebhookPayload payload = createTestPayload();
        ReviewSession session = new ReviewSession("testowner", "testrepo", 1L, null);

        when(sessionService.getOrCreateSession("testowner", "testrepo", 1L, SESSION_PROMPT_KEY)).thenReturn(session);
        when(sessionService.addMessage(any(), anyString(), anyString())).thenReturn(session);
        when(repositoryClient.getPullRequestDiff("testowner", "testrepo", 1L))
                .thenReturn("diff --git a/file.txt b/file.txt\n+new line");
        when(aiClient.chat(eq(List.of()), anyString(), eq(List.of()), eq(TEST_PROMPT), any()))
                .thenReturn(ChatTurn.text("Looks good!"));

        codeReviewService.reviewPullRequest(payload, null, PostReviewAction.NONE);

        verify(repositoryClient).postReview(
                eq("testowner"), eq("testrepo"), eq(1L), contains("Looks good!"), eq(PostReviewAction.NONE));
        verify(sessionService).getOrCreateSession("testowner", "testrepo", 1L, SESSION_PROMPT_KEY);
        verify(sessionService, times(2)).addMessage(any(), anyString(), anyString());
    }

    @Test
    void reviewPullRequest_submitsTheReviewWithTheGivenAction() {
        stubReview("Looks good!");

        codeReviewService.reviewPullRequest(createTestPayload(), null, PostReviewAction.APPROVE);

        verify(repositoryClient).postReview(
                eq("testowner"), eq("testrepo"), eq(1L), contains("Looks good!"), eq(PostReviewAction.APPROVE));
        verify(repositoryClient, never()).postReviewComment(anyString(), anyString(), anyLong(), anyString());
    }

    private void stubReview(String review) {
        ReviewSession session = new ReviewSession("testowner", "testrepo", 1L, null);
        when(sessionService.getOrCreateSession("testowner", "testrepo", 1L, SESSION_PROMPT_KEY)).thenReturn(session);
        when(sessionService.addMessage(any(), anyString(), anyString())).thenReturn(session);
        when(repositoryClient.getPullRequestDiff("testowner", "testrepo", 1L))
                .thenReturn("diff --git a/file.txt b/file.txt\n+new line");
        when(aiClient.chat(eq(List.of()), anyString(), eq(List.of()), eq(TEST_PROMPT), any()))
                .thenReturn(ChatTurn.text(review));
    }

    @ParameterizedTest
    @CsvSource({"END_TURN, false", "MAX_TOKENS, true"})
    void reviewPullRequest_emptyAnswerPostsANotice_withATokenBudgetHintWhenTheModelRanOutOfIt(
            StopReason stopReason, boolean hint) {
        WebhookPayload payload = createTestPayload();
        ReviewSession session = new ReviewSession("testowner", "testrepo", 1L, null);
        when(sessionService.getOrCreateSession("testowner", "testrepo", 1L, SESSION_PROMPT_KEY)).thenReturn(session);
        when(sessionService.addMessage(any(), anyString(), anyString())).thenReturn(session);
        when(repositoryClient.getPullRequestDiff("testowner", "testrepo", 1L))
                .thenReturn("diff --git a/file.txt b/file.txt\n+new line");
        when(aiClient.chat(eq(List.of()), anyString(), eq(List.of()), eq(TEST_PROMPT), any()))
                .thenReturn(new ChatTurn("", List.of(), stopReason, 0L, 0L));

        codeReviewService.reviewPullRequest(payload, null, PostReviewAction.NONE);

        ArgumentCaptor<String> comment = ArgumentCaptor.forClass(String.class);
        verify(repositoryClient).postReview(eq("testowner"), eq("testrepo"), eq(1L), comment.capture(), eq(PostReviewAction.NONE));
        assertTrue(comment.getValue().contains(EMPTY_REVIEW));
        assertEquals(hint, comment.getValue().contains(TOKEN_BUDGET_HINT));
    }

    @Test
    void reviewPullRequest_aiFailurePropagatesAndPostsNothing() {
        WebhookPayload payload = createTestPayload();
        ReviewSession session = new ReviewSession("testowner", "testrepo", 1L, null);
        when(sessionService.getOrCreateSession("testowner", "testrepo", 1L, SESSION_PROMPT_KEY)).thenReturn(session);
        when(repositoryClient.getPullRequestDiff("testowner", "testrepo", 1L))
                .thenReturn("diff --git a/file.txt b/file.txt\n+new line");
        when(aiClient.chat(eq(List.of()), anyString(), eq(List.of()), eq(TEST_PROMPT), any()))
                .thenThrow(new IllegalStateException("HTTP 429"));

        RuntimeException thrown = assertThrows(RuntimeException.class,
                () -> codeReviewService.reviewPullRequest(payload, null, PostReviewAction.NONE));

        assertEquals("All 1 chunk(s) failed during review", thrown.getMessage());
        verify(repositoryClient, never()).postReview(anyString(), anyString(), anyLong(), anyString(), any());
        verify(sessionService, never()).addMessage(any(), anyString(), anyString());
    }

    @Test
    void reviewPullRequest_existingSession_aiFailurePropagatesAndPostsNothing() {
        WebhookPayload payload = createTestPayload();
        ReviewSession session = new ReviewSession("testowner", "testrepo", 1L, null);
        session.addMessage("user", "Previous question");
        session.addMessage("assistant", "Previous answer");
        IllegalStateException aiFailure = new IllegalStateException("HTTP 429");
        when(sessionService.getOrCreateSession("testowner", "testrepo", 1L, SESSION_PROMPT_KEY)).thenReturn(session);
        when(repositoryClient.getPullRequestDiff("testowner", "testrepo", 1L)).thenReturn("new diff content");
        when(aiClient.chat(anyList(), anyString(), eq(List.of()), eq(TEST_PROMPT), any())).thenThrow(aiFailure);

        IllegalStateException thrown = assertThrows(IllegalStateException.class,
                () -> codeReviewService.reviewPullRequest(payload, null, PostReviewAction.NONE));

        assertEquals(aiFailure, thrown);
        verify(repositoryClient, never()).postReview(anyString(), anyString(), anyLong(), anyString(), any());
    }

    @Test
    void reviewPullRequest_excludedFilePatterns_stripsMatchingFilesFromDiff() {
        codeReviewService = new CodeReviewService(repositoryClient, aiClient,
                sessionService, BOT_ACCOUNT, new ReviewConfigProperties(), SESSION_PROMPT_KEY, TEST_PROMPT,
                120000, 8, 60000, "package-lock.json, *.min.js", null);
        WebhookPayload payload = createTestPayload();
        ReviewSession session = new ReviewSession("testowner", "testrepo", 1L, null);

        when(sessionService.getOrCreateSession("testowner", "testrepo", 1L, SESSION_PROMPT_KEY)).thenReturn(session);
        when(sessionService.addMessage(any(), anyString(), anyString())).thenReturn(session);
        when(repositoryClient.getPullRequestDiff("testowner", "testrepo", 1L))
                .thenReturn("""
                        diff --git a/package-lock.json b/package-lock.json
                        +noise
                        diff --git a/src/Foo.java b/src/Foo.java
                        +int x = 1;
                        diff --git a/web/app.min.js b/web/app.min.js
                        +minified
                        """);
        when(aiClient.chat(eq(List.of()), anyString(), eq(List.of()), eq(TEST_PROMPT), any()))
                .thenReturn(ChatTurn.text("Looks good!"));

        codeReviewService.reviewPullRequest(payload, null, PostReviewAction.NONE);

        ArgumentCaptor<String> userMessage = ArgumentCaptor.forClass(String.class);
        verify(aiClient).chat(eq(List.of()), userMessage.capture(), eq(List.of()), eq(TEST_PROMPT), any());
        String sentToAi = userMessage.getValue();
        assertTrue(sentToAi.contains("src/Foo.java"), "kept file should reach the AI");
        assertFalse(sentToAi.contains("package-lock.json"), "excluded exact filename should be stripped");
        assertFalse(sentToAi.contains("app.min.js"), "excluded glob match should be stripped");
    }

    @Test
    void reviewPullRequest_emptyDiff_skipsReview() {
        WebhookPayload payload = createTestPayload();

        when(repositoryClient.getPullRequestDiff("testowner", "testrepo", 1L))
                .thenReturn("");

        codeReviewService.reviewPullRequest(payload, null, PostReviewAction.NONE);

        verify(aiClient, never()).chat(any(), any(), any(), any(), any());
        verify(repositoryClient, never()).postReview(anyString(), anyString(), anyLong(), anyString(), any());
    }

    @Test
    void reviewPullRequest_withPromptName_usesConfiguredBotPrompt() {
        WebhookPayload payload = createTestPayload();
        ReviewSession session = new ReviewSession("testowner", "testrepo", 1L, "security");

        when(sessionService.getOrCreateSession("testowner", "testrepo", 1L, SESSION_PROMPT_KEY)).thenReturn(session);
        when(sessionService.addMessage(any(), anyString(), anyString())).thenReturn(session);
        when(repositoryClient.getPullRequestDiff("testowner", "testrepo", 1L))
                .thenReturn("diff --git a/file.txt b/file.txt\n+new line");
        when(aiClient.chat(eq(List.of()), anyString(), eq(List.of()), eq(TEST_PROMPT), any()))
                .thenReturn(ChatTurn.text("Bot prompt used."));

        codeReviewService.reviewPullRequest(payload, "security", PostReviewAction.NONE);

        verify(repositoryClient).postReview(
                eq("testowner"), eq("testrepo"), eq(1L), contains("Bot prompt used."), eq(PostReviewAction.NONE));
    }

    @Test
    void reviewPullRequest_withConfiguredSystemPrompt_usesBotPrompt() {
        codeReviewService = new CodeReviewService(repositoryClient, aiClient,
                sessionService, BOT_ACCOUNT, new ReviewConfigProperties(), SESSION_PROMPT_KEY, "Configured review prompt",
                120000, 8, 60000, "", null);
        WebhookPayload payload = createTestPayload();
        ReviewSession session = new ReviewSession("testowner", "testrepo", 1L, null);

        when(sessionService.getOrCreateSession("testowner", "testrepo", 1L, SESSION_PROMPT_KEY)).thenReturn(session);
        when(sessionService.addMessage(any(), anyString(), anyString())).thenReturn(session);
        when(repositoryClient.getPullRequestDiff("testowner", "testrepo", 1L))
                .thenReturn("diff --git a/file.txt b/file.txt\n+new line");
        when(aiClient.chat(eq(List.of()), anyString(), eq(List.of()), eq("Configured review prompt"), any()))
                .thenReturn(ChatTurn.text("Configured prompt used."));

        codeReviewService.reviewPullRequest(payload, null, PostReviewAction.NONE);

        verify(repositoryClient).postReview(
                eq("testowner"), eq("testrepo"), eq(1L), contains("Configured prompt used."), eq(PostReviewAction.NONE));
    }

    @Test
    void reviewPullRequest_existingSession_usesChat() {
        WebhookPayload payload = createTestPayload();
        ReviewSession session = new ReviewSession("testowner", "testrepo", 1L, null);
        session.addMessage("user", "Previous question");
        session.addMessage("assistant", "Previous answer");

        when(sessionService.getOrCreateSession("testowner", "testrepo", 1L, SESSION_PROMPT_KEY)).thenReturn(session);
        when(sessionService.addMessage(any(), anyString(), anyString())).thenReturn(session);
        when(sessionService.toAiMessages(session)).thenReturn(List.of(
                AiMessage.builder().role("user").content("Previous question").build(),
                AiMessage.builder().role("assistant").content("Previous answer").build()
        ));
        when(repositoryClient.getPullRequestDiff("testowner", "testrepo", 1L))
                .thenReturn("new diff content");
        when(aiClient.chat(anyList(), anyString(), eq(List.of()), eq(TEST_PROMPT), any()))
                .thenReturn(ChatTurn.text("Updated review"));

        codeReviewService.reviewPullRequest(payload, null, PostReviewAction.NONE);

        ArgumentCaptor<String> modelInput = ArgumentCaptor.forClass(String.class);
        verify(aiClient).chat(anyList(), modelInput.capture(), eq(List.of()), eq(TEST_PROMPT), any());
        assertTrue(modelInput.getValue().contains("new diff content"));
        assertFalse(modelInput.getValue().contains("**Additional Context:**"));
        verify(sessionService).addMessage(session, "user", modelInput.getValue());
    }

    @Test
    void reviewPullRequest_existingSessionIncludesFreshContextButStoresOnlyUpdate() {
        WebhookPayload payload = createTestPayload();
        ReviewSession session = new ReviewSession("testowner", "testrepo", 1L, null);
        session.addMessage("user", "Previous question");
        session.addMessage("assistant", "Previous answer");
        List<AiMessage> history = List.of(
                AiMessage.builder().role("user").content("Previous question").build(),
                AiMessage.builder().role("assistant").content("Previous answer").build());
        String diff = "diff --git a/src/Foo.java b/src/Foo.java\n+int x = 1;";
        String latestFileContent = "class Foo { int x = 1; int unchangedField = 2; }";

        when(sessionService.getOrCreateSession("testowner", "testrepo", 1L, SESSION_PROMPT_KEY)).thenReturn(session);
        when(sessionService.addMessage(any(), anyString(), anyString())).thenReturn(session);
        when(sessionService.toAiMessages(session)).thenReturn(history);
        when(repositoryClient.getPullRequestDiff("testowner", "testrepo", 1L)).thenReturn(diff);
        when(repositoryClient.getFileContent("testowner", "testrepo", "src/Foo.java", "feature-branch"))
                .thenReturn(latestFileContent);
        when(aiClient.chat(anyList(), anyString(), eq(List.of()), eq(TEST_PROMPT), any())).thenReturn(ChatTurn.text("Updated review"));

        assertTrue(codeReviewService.reviewPullRequest(payload, null, PostReviewAction.NONE));

        ArgumentCaptor<String> modelInput = ArgumentCaptor.forClass(String.class);
        verify(aiClient).chat(eq(history), modelInput.capture(), eq(List.of()), eq(TEST_PROMPT), any());
        assertTrue(modelInput.getValue().contains(diff));
        assertTrue(modelInput.getValue().contains("**Additional Context:**"));
        assertTrue(modelInput.getValue().contains(latestFileContent));

        ArgumentCaptor<String> storedMessage = ArgumentCaptor.forClass(String.class);
        verify(sessionService).addMessage(eq(session), eq("user"), storedMessage.capture());
        assertTrue(storedMessage.getValue().contains(diff));
        assertFalse(storedMessage.getValue().contains("**Additional Context:**"));
        assertFalse(storedMessage.getValue().contains(latestFileContent));
        verify(sessionService).addMessage(session, "assistant", "Updated review");
    }

    @Test
    void handleBotCommand_addsReactionAndResponds() {
        WebhookPayload payload = createCommentPayload("@ai_bot explain this");
        ReviewSession session = new ReviewSession("testowner", "testrepo", 1L, null);
        session.addMessage("user", "Initial context");
        session.addMessage("assistant", "Initial review");

        when(sessionService.getOrCreateSession("testowner", "testrepo", 1L, SESSION_PROMPT_KEY)).thenReturn(session);
        when(sessionService.addMessage(any(), anyString(), anyString())).thenReturn(session);
        when(sessionService.toAiMessages(session)).thenReturn(List.of(
                AiMessage.builder().role("user").content("Initial context").build(),
                AiMessage.builder().role("assistant").content("Initial review").build()
        ));
        when(repositoryClient.getPullRequestDiff("testowner", "testrepo", 1L))
                .thenReturn("");
        when(aiClient.chat(anyList(), eq("@ai_bot explain this"), eq(List.of()), eq(TEST_PROMPT), any()))
                .thenReturn(ChatTurn.text("Here's my explanation"));

        codeReviewService.handleBotCommand(payload, null);

        verify(repositoryClient).addReaction("testowner", "testrepo", CommentId.NumericCommentId.of(42L), "eyes");
        verify(repositoryClient).postPullRequestComment(eq("testowner"), eq("testrepo"), eq(1L), contains("Here's my explanation"));
    }

    @Test
    void handleBotCommand_commentWriteFailurePropagates() {
        WebhookPayload payload = createCommentPayload("@ai_bot explain this");
        ReviewSession session = new ReviewSession("testowner", "testrepo", 1L, null);
        session.addMessage("user", "Initial context");
        session.addMessage("assistant", "Initial review");
        IllegalStateException writeFailure = new IllegalStateException("comment write failed");

        when(sessionService.getOrCreateSession("testowner", "testrepo", 1L, SESSION_PROMPT_KEY))
                .thenReturn(session);
        when(sessionService.addMessage(any(), anyString(), anyString())).thenReturn(session);
        when(sessionService.toAiMessages(session)).thenReturn(List.of(
                AiMessage.builder().role("user").content("Initial context").build(),
                AiMessage.builder().role("assistant").content("Initial review").build()
        ));
        when(repositoryClient.getPullRequestDiff(any(), any(), anyLong())).thenReturn("Some random diff");
        when(aiClient.chat(anyList(), anyString(), eq(List.of()), eq(TEST_PROMPT), any()))
                .thenReturn(ChatTurn.text("Generated response"));
        doThrow(writeFailure).when(repositoryClient)
                .postPullRequestComment(eq("testowner"), eq("testrepo"), eq(1L), anyString());

        IllegalStateException thrown = assertThrows(IllegalStateException.class,
                () -> codeReviewService.handleBotCommand(payload, null));

        assertEquals(writeFailure, thrown);
        verify(sessionService, never()).compactContextWindow(session);
    }

    @Test
    void handleBotCommand_existingSessionIncludesLatestDiffButStoresOriginalComment() {
        String comment = "@ai_bot explain the updated implementation";
        String latestDiff = "diff --git a/Foo.java b/Foo.java\n+int current = 2;";
        WebhookPayload payload = createCommentPayload(comment);
        ReviewSession session = new ReviewSession("testowner", "testrepo", 1L, null);
        session.addMessage("user", "Initial context");
        session.addMessage("assistant", "Initial review");

        when(sessionService.getOrCreateSession("testowner", "testrepo", 1L, SESSION_PROMPT_KEY))
                .thenReturn(session);
        when(sessionService.addMessage(any(), anyString(), anyString())).thenReturn(session);
        when(sessionService.toAiMessages(session)).thenReturn(List.of(
                AiMessage.builder().role("user").content("Initial context").build(),
                AiMessage.builder().role("assistant").content("Initial review").build()
        ));
        when(repositoryClient.getPullRequestDiff("testowner", "testrepo", 1L))
                .thenReturn(latestDiff);
        when(aiClient.chat(anyList(), anyString(), eq(List.of()), eq(TEST_PROMPT), any()))
                .thenReturn(ChatTurn.text("Updated explanation"));

        codeReviewService.handleBotCommand(payload, null);

        ArgumentCaptor<String> modelInput = ArgumentCaptor.forClass(String.class);
        verify(aiClient).chat(anyList(), modelInput.capture(), eq(List.of()), eq(TEST_PROMPT), any());
        assertTrue(modelInput.getValue().contains(comment));
        assertTrue(modelInput.getValue().contains("Current pull request diff:"));
        assertTrue(modelInput.getValue().contains(latestDiff));
        verify(sessionService).addMessage(session, "user", comment);
        verify(sessionService).addMessage(session, "assistant", "Updated explanation");
    }

    @Test
    void handleBotCommand_newSessionKeepsDiffInInitialContextOnly() {
        String comment = "@ai_bot explain this";
        String latestDiff = "diff --git a/Foo.java b/Foo.java\n+int current = 2;";
        WebhookPayload payload = createCommentPayload(comment);
        ReviewSession session = new ReviewSession("testowner", "testrepo", 1L, null);

        when(sessionService.getOrCreateSession("testowner", "testrepo", 1L, SESSION_PROMPT_KEY))
                .thenReturn(session);
        when(sessionService.addMessage(any(), anyString(), anyString())).thenReturn(session);
        when(repositoryClient.getPullRequestDiff("testowner", "testrepo", 1L))
                .thenReturn(latestDiff);
        when(aiClient.chat(anyList(), eq(comment), eq(List.of()), eq(TEST_PROMPT), any()))
                .thenReturn(ChatTurn.text("Explanation"));

        codeReviewService.handleBotCommand(payload, null);

        verify(sessionService).addMessage(eq(session), eq("user"), contains(latestDiff));
        verify(aiClient).chat(anyList(), eq(comment), eq(List.of()), eq(TEST_PROMPT), any());
        verify(sessionService).addMessage(session, "user", comment);
    }

    @Test
    void handleBotCommand_existingSessionTruncatesLatestDiff() {
        String comment = "@ai_bot inspect the latest change";
        String omittedTail = "OMITTED_TAIL";
        String oversizedDiff = "x".repeat(CodeReviewService.MAX_DIFF_CHARS_FOR_CONTEXT) + omittedTail;
        WebhookPayload payload = createCommentPayload(comment);
        ReviewSession session = new ReviewSession("testowner", "testrepo", 1L, null);
        session.addMessage("user", "Initial context");

        when(sessionService.getOrCreateSession("testowner", "testrepo", 1L, SESSION_PROMPT_KEY))
                .thenReturn(session);
        when(sessionService.addMessage(any(), anyString(), anyString())).thenReturn(session);
        when(sessionService.toAiMessages(session)).thenReturn(List.of(
                AiMessage.builder().role("user").content("Initial context").build()
        ));
        when(repositoryClient.getPullRequestDiff("testowner", "testrepo", 1L))
                .thenReturn(oversizedDiff);
        when(aiClient.chat(anyList(), anyString(), eq(List.of()), eq(TEST_PROMPT), any()))
                .thenReturn(ChatTurn.text("Result"));

        codeReviewService.handleBotCommand(payload, null);

        ArgumentCaptor<String> modelInput = ArgumentCaptor.forClass(String.class);
        verify(aiClient).chat(anyList(), modelInput.capture(), eq(List.of()), eq(TEST_PROMPT), any());
        assertTrue(modelInput.getValue().contains("...(truncated)"));
        assertFalse(modelInput.getValue().contains(omittedTail));
    }

    @Test
    void handleBotCommand_existingSessionStopsWhenLatestDiffFetchFails() {
        WebhookPayload payload = createCommentPayload("@ai_bot inspect the latest change");
        ReviewSession session = new ReviewSession("testowner", "testrepo", 1L, null);
        session.addMessage("user", "Initial context");

        when(sessionService.getOrCreateSession("testowner", "testrepo", 1L, SESSION_PROMPT_KEY))
                .thenReturn(session);
        when(repositoryClient.getPullRequestDiff("testowner", "testrepo", 1L))
                .thenThrow(new IllegalStateException("diff fetch failed"));


        assertThrows(IllegalStateException.class, () ->codeReviewService.handleBotCommand(payload, null));

        verify(aiClient, never()).chat(anyList(), anyString(), eq(List.of()), anyString(), any());
        verify(repositoryClient, never()).postPullRequestComment(
                anyString(), anyString(), anyLong(), anyString());
    }

    @Test
    void handleBotCommand_existingSessionStopsWhenLatestDiffIsNull() {
        WebhookPayload payload = createCommentPayload("@ai_bot inspect the latest change");
        ReviewSession session = new ReviewSession("testowner", "testrepo", 1L, null);
        session.addMessage("user", "Initial context");

        when(sessionService.getOrCreateSession("testowner", "testrepo", 1L, SESSION_PROMPT_KEY))
                .thenReturn(session);
        when(repositoryClient.getPullRequestDiff("testowner", "testrepo", 1L))
                .thenReturn(null);

        codeReviewService.handleBotCommand(payload, null);

        verify(aiClient, never()).chat(anyList(), anyString(), eq(List.of()), anyString(), any());
        verify(repositoryClient, never()).postPullRequestComment(
                anyString(), anyString(), anyLong(), anyString());
    }

    @Test
    void handlePrClosed_deletesSession() {
        WebhookPayload payload = createTestPayload();

        codeReviewService.handlePrClosed(payload);

        verify(sessionService).deleteSession("testowner", "testrepo", 1L);
    }

    @Test
    void formatReviewComment_containsHeader() {
        String result = codeReviewService.formatReviewComment("some review text");
        assertTrue(result.contains("🤖 AI Code Review"));
        assertTrue(result.contains("some review text"));
        assertTrue(result.contains("Automated review by AI Git Bot"));
    }

    @Test
    void formatBotResponse_containsHeader() {
        String result = codeReviewService.formatBotResponse("some response");
        assertTrue(result.contains("🤖 Bot Response"));
        assertTrue(result.contains("some response"));
        assertTrue(result.contains("Response by AI Git Bot"));
    }

    @Test
    void handleInlineComment_postsInlineReviewComment() {
        WebhookPayload payload = createInlineCommentPayload(
                "@ai_bot explain this", "src/main/java/Foo.java",
                "@@ -10,7 +10,7 @@\n code context", 15);
        ReviewSession session = new ReviewSession("testowner", "testrepo", 1L, null);
        session.addMessage("user", "Initial context");
        session.addMessage("assistant", "Initial review");

        when(sessionService.getOrCreateSession("testowner", "testrepo", 1L, SESSION_PROMPT_KEY)).thenReturn(session);
        when(sessionService.addMessage(any(), anyString(), anyString())).thenReturn(session);
        when(sessionService.toAiMessages(session)).thenReturn(List.of(
                AiMessage.builder().role("user").content("Initial context").build(),
                AiMessage.builder().role("assistant").content("Initial review").build()
        ));
        when(aiClient.chat(anyList(), contains("src/main/java/Foo.java"), eq(List.of()), eq(TEST_PROMPT), any()))
                .thenReturn(ChatTurn.text("Here's the explanation"));

        codeReviewService.handleInlineComment(payload, null);

        verify(repositoryClient).addReaction("testowner", "testrepo", CommentId.NumericCommentId.of(55L), "eyes");
        verify(repositoryClient).postInlineReviewComment(
                eq("testowner"), eq("testrepo"), eq(1L),
                eq("src/main/java/Foo.java"), eq(15),
                contains("Here's the explanation"));
    }

    @Test
    void handleInlineComment_aiFailurePropagatesAndPostsNothing() {
        WebhookPayload payload = createInlineCommentPayload(
                "@ai_bot explain this", "src/main/java/Foo.java",
                "@@ -10,7 +10,7 @@\n code context", 15);
        ReviewSession session = new ReviewSession("testowner", "testrepo", 1L, null);
        IllegalStateException aiFailure = new IllegalStateException("HTTP 429");
        when(sessionService.getOrCreateSession("testowner", "testrepo", 1L, SESSION_PROMPT_KEY)).thenReturn(session);
        when(aiClient.chat(anyList(), anyString(), eq(List.of()), eq(TEST_PROMPT), any())).thenThrow(aiFailure);

        IllegalStateException thrown = assertThrows(IllegalStateException.class,
                () -> codeReviewService.handleInlineComment(payload, null));

        assertEquals(aiFailure, thrown);
        verify(repositoryClient, never()).postInlineReviewComment(
                anyString(), anyString(), anyLong(), anyString(), anyInt(), anyString());
        verify(repositoryClient, never()).postPullRequestComment(anyString(), anyString(), anyLong(), anyString());
    }

    @Test
    void handleInlineComment_fallsBackToRegularComment_whenNoLine() {
        WebhookPayload payload = createInlineCommentPayload(
                "@ai_bot explain this", "src/main/java/Foo.java",
                "@@ -10,7 +10,7 @@\n code context", null);
        ReviewSession session = new ReviewSession("testowner", "testrepo", 1L, null);
        session.addMessage("user", "Initial context");
        session.addMessage("assistant", "Initial review");

        when(sessionService.getOrCreateSession("testowner", "testrepo", 1L, SESSION_PROMPT_KEY)).thenReturn(session);
        when(sessionService.addMessage(any(), anyString(), anyString())).thenReturn(session);
        when(sessionService.toAiMessages(session)).thenReturn(List.of(
                AiMessage.builder().role("user").content("Initial context").build(),
                AiMessage.builder().role("assistant").content("Initial review").build()
        ));
        when(aiClient.chat(anyList(), anyString(), eq(List.of()), eq(TEST_PROMPT), any()))
                .thenReturn(ChatTurn.text("Explanation without line"));

        codeReviewService.handleInlineComment(payload, null);

        verify(repositoryClient, never()).postInlineReviewComment(anyString(), anyString(), anyLong(),
                anyString(), anyInt(), anyString());
        verify(repositoryClient).postPullRequestComment(eq("testowner"), eq("testrepo"), eq(1L),
                contains("Explanation without line"));
    }

    @Test
    void buildInlineCommentContext_includesFileAndDiffHunk() {
        String result = codeReviewService.buildInlineCommentContext(
                "src/Main.java", "@@ -1,5 +1,5 @@\n code", "@ai_bot explain this");
        assertTrue(result.contains("src/Main.java"));
        assertTrue(result.contains("@@ -1,5 +1,5 @@"));
        assertTrue(result.contains("@ai_bot explain this"));
    }

    @Test
    void buildInlineCommentContext_withoutDiffHunk() {
        String result = codeReviewService.buildInlineCommentContext(
                "src/Main.java", null, "@ai_bot what is this?");
        assertTrue(result.contains("src/Main.java"));
        assertFalse(result.contains("diff hunk"));
        assertTrue(result.contains("@ai_bot what is this?"));
    }

    @Test
    void resolvePrNumber_fromIssue() {
        WebhookPayload payload = createCommentPayload("test");
        Long result = codeReviewService.resolvePrNumber(payload);
        assertEquals(1L, result);
    }

    @Test
    void resolvePrNumber_fromPullRequest() {
        WebhookPayload payload = new WebhookPayload();
        WebhookPayload.PullRequest pr = new WebhookPayload.PullRequest();
        pr.setNumber(5L);
        payload.setPullRequest(pr);
        Long result = codeReviewService.resolvePrNumber(payload);
        assertEquals(5L, result);
    }

    @Test
    void handleReviewSubmitted_fetchesAndProcessesBotMentions() {
        WebhookPayload payload = createReviewSubmittedPayload();
        ReviewSession session = new ReviewSession("testowner", "testrepo", 2L, null);
        session.addMessage("user", "Initial context");
        session.addMessage("assistant", "Initial review");

        when(sessionService.getOrCreateSession("testowner", "testrepo", 2L, SESSION_PROMPT_KEY)).thenReturn(session);
        when(sessionService.addMessage(any(), anyString(), anyString())).thenReturn(session);
        when(sessionService.toAiMessages(session)).thenReturn(List.of(
                AiMessage.builder().role("user").content("Initial context").build(),
                AiMessage.builder().role("assistant").content("Initial review").build()
        ));

        // Set up review fetching
        GiteaReview review = new GiteaReview();
        review.setId(10L);
        review.setState("COMMENT");
        when(repositoryClient.getReviews("testowner", "testrepo", 2L))
                .thenReturn(List.of(review));

        // Set up review comments - one with bot mention, one without
        GiteaReviewComment botComment = new GiteaReviewComment();
        botComment.setId(CommentId.NumericCommentId.of(100L));
        botComment.setBody("@ai_bot explain this");
        botComment.setPath("src/main/java/Foo.java");
        botComment.setDiffHunk("@@ -10,7 +10,7 @@\n code");
        botComment.setLine(15);

        GiteaReviewComment normalComment = new GiteaReviewComment();
        normalComment.setId(CommentId.NumericCommentId.of(101L));
        normalComment.setBody("just a regular comment");
        normalComment.setPath("src/main/java/Bar.java");
        normalComment.setLine(5);

        when(repositoryClient.getReviewComments("testowner", "testrepo", 2L, 10L))
                .thenReturn(List.of(botComment, normalComment));

        when(aiClient.chat(anyList(), contains("src/main/java/Foo.java"), eq(List.of()), eq(TEST_PROMPT), any()))
                .thenReturn(ChatTurn.text("Here's the explanation"));

        codeReviewService.handleReviewSubmitted(payload, null);

        // Should only process the bot-mentioning comment
        verify(repositoryClient).addReaction("testowner", "testrepo", CommentId.NumericCommentId.of(100L), "eyes");
        verify(repositoryClient).postInlineReviewComment(
                eq("testowner"), eq("testrepo"), eq(2L),
                eq("src/main/java/Foo.java"), eq(15),
                contains("Here's the explanation"));

        // Should NOT react to the normal comment
        verify(repositoryClient, never()).addReaction("testowner", "testrepo", CommentId.NumericCommentId.of(101L), "eyes");
    }

    @Test
    void handleReviewSubmitted_oneFailedCommentDoesNotFailTheOthers() {
        stubReviewWithBotMentions(mentionOn("src/main/java/Foo.java", 100L), mentionOn("src/main/java/Bar.java", 101L));
        when(aiClient.chat(anyList(), contains("src/main/java/Foo.java"), eq(List.of()), eq(TEST_PROMPT), any()))
                .thenThrow(new IllegalStateException("HTTP 429"));
        when(aiClient.chat(anyList(), contains("src/main/java/Bar.java"), eq(List.of()), eq(TEST_PROMPT), any()))
                .thenReturn(ChatTurn.text("Here's the explanation"));

        assertDoesNotThrow(() -> codeReviewService.handleReviewSubmitted(createReviewSubmittedPayload(), null));

        verify(repositoryClient).postInlineReviewComment(eq("testowner"), eq("testrepo"), eq(2L),
                eq("src/main/java/Bar.java"), eq(15), contains("Here's the explanation"));
    }

    @Test
    void handleReviewSubmitted_failsWhenEveryCommentFailed() {
        stubReviewWithBotMentions(mentionOn("src/main/java/Foo.java", 100L), mentionOn("src/main/java/Bar.java", 101L));
        IllegalStateException aiFailure = new IllegalStateException("HTTP 429");
        when(aiClient.chat(anyList(), anyString(), eq(List.of()), eq(TEST_PROMPT), any())).thenThrow(aiFailure);

        IllegalStateException thrown = assertThrows(IllegalStateException.class,
                () -> codeReviewService.handleReviewSubmitted(createReviewSubmittedPayload(), null));

        assertEquals("All 2 review comment(s) failed", thrown.getMessage());
        assertEquals(aiFailure, thrown.getCause());
        verify(repositoryClient, never()).postInlineReviewComment(
                anyString(), anyString(), anyLong(), anyString(), anyInt(), anyString());
    }

    private void stubReviewWithBotMentions(GiteaReviewComment... comments) {
        ReviewSession session = new ReviewSession("testowner", "testrepo", 2L, null);
        session.addMessage("user", "Initial context");
        session.addMessage("assistant", "Initial review");
        when(sessionService.getOrCreateSession("testowner", "testrepo", 2L, SESSION_PROMPT_KEY)).thenReturn(session);
        lenient().when(sessionService.addMessage(any(), anyString(), anyString())).thenReturn(session);
        GiteaReview review = new GiteaReview();
        review.setId(10L);
        when(repositoryClient.getReviews("testowner", "testrepo", 2L)).thenReturn(List.of(review));
        when(repositoryClient.getReviewComments("testowner", "testrepo", 2L, 10L)).thenReturn(List.of(comments));
    }

    private static GiteaReviewComment mentionOn(String path, long id) {
        GiteaReviewComment comment = new GiteaReviewComment();
        comment.setId(CommentId.NumericCommentId.of(id));
        comment.setBody("@ai_bot explain this");
        comment.setPath(path);
        comment.setDiffHunk("@@ -10,7 +10,7 @@\n code");
        comment.setLine(15);
        return comment;
    }

    @Test
    void handleReviewSubmitted_reviewsUnavailable_answersNothingAndDoesNotThrow() {
        when(repositoryClient.getReviews("testowner", "testrepo", 2L))
                .thenThrow(new IllegalStateException("Git provider unavailable"));

        assertDoesNotThrow(() -> codeReviewService.handleReviewSubmitted(createReviewSubmittedPayload(), null));

        verify(sessionService, never()).getOrCreateSession(any(), any(), any(), any());
        verify(aiClient, never()).chat(anyList(), anyString(), eq(List.of()), anyString(), any());
    }

    @Test
    void handleReviewSubmitted_failureAfterMentionsWereFound_failsTheRun() {
        stubReviewWithBotMentions(mentionOn("src/main/java/Foo.java", 100L));
        when(sessionService.getOrCreateSession("testowner", "testrepo", 2L, SESSION_PROMPT_KEY))
                .thenThrow(new IllegalStateException("database unavailable"));

        IllegalStateException thrown = assertThrows(IllegalStateException.class,
                () -> codeReviewService.handleReviewSubmitted(createReviewSubmittedPayload(), null));

        assertEquals("database unavailable", thrown.getMessage());
    }

    @Test
    void handleReviewSubmitted_noReviews_doesNothing() {
        WebhookPayload payload = createReviewSubmittedPayload();

        when(repositoryClient.getReviews("testowner", "testrepo", 2L))
                .thenReturn(List.of());

        codeReviewService.handleReviewSubmitted(payload, null);

        verify(aiClient, never()).chat(anyList(), anyString(), eq(List.of()), anyString(), any());
    }

    @Test
    void handleReviewSubmitted_noBotMentions_doesNothing() {
        WebhookPayload payload = createReviewSubmittedPayload();


        GiteaReview review = new GiteaReview();
        review.setId(10L);
        when(repositoryClient.getReviews("testowner", "testrepo", 2L))
                .thenReturn(List.of(review));

        GiteaReviewComment normalComment = new GiteaReviewComment();
        normalComment.setId(CommentId.NumericCommentId.of(101L));
        normalComment.setBody("just a regular comment");
        when(repositoryClient.getReviewComments("testowner", "testrepo", 2L, 10L))
                .thenReturn(List.of(normalComment));

        codeReviewService.handleReviewSubmitted(payload, null);

        verify(aiClient, never()).chat(anyList(), anyString(), eq(List.of()), anyString(), any());
    }

    @Test
    void handleReviewSubmitted_botOwnComments_filtered() {
        WebhookPayload payload = createReviewSubmittedPayload();
        // Everything an unfiltered comment would get answered with, so only the filter can
        // keep the AI from being asked; lenient because the filter returns before using it.
        ReviewSession session = new ReviewSession("testowner", "testrepo", 2L, null);
        lenient().when(sessionService.getOrCreateSession("testowner", "testrepo", 2L, SESSION_PROMPT_KEY))
                .thenReturn(session);
        lenient().when(sessionService.addMessage(any(), anyString(), anyString())).thenReturn(session);
        lenient().when(sessionService.toAiMessages(session)).thenReturn(List.of());
        lenient().when(aiClient.chat(anyList(), anyString(), eq(List.of()), anyString(), any())).thenReturn(ChatTurn.text("answer"));

        GiteaReview review = new GiteaReview();
        review.setId(10L);
        when(repositoryClient.getReviews("testowner", "testrepo", 2L))
                .thenReturn(List.of(review));

        // Bot's own comment that mentions itself (e.g. from its formatted response)
        GiteaReviewComment botOwnComment = new GiteaReviewComment();
        botOwnComment.setId(CommentId.NumericCommentId.of(200L));
        botOwnComment.setBody("## 🤖 Bot Response\n\nSome answer mentioning @ai_bot");
        botOwnComment.setPath("src/main/java/Foo.java");
        botOwnComment.setLine(10);
        // Recognised by the id of BOT_ACCOUNT, not by the login.
        GiteaReview.GiteaUser botUser = new GiteaReview.GiteaUser();
        botUser.setId(1L);
        botUser.setLogin("renamed_bot");
        botOwnComment.setUser(botUser);

        when(repositoryClient.getReviewComments("testowner", "testrepo", 2L, 10L))
                .thenReturn(List.of(botOwnComment));

        codeReviewService.handleReviewSubmitted(payload, null);

        // Bot's own comment should be filtered out — no AI call, no reaction
        verify(aiClient, never()).chat(anyList(), anyString(), eq(List.of()), anyString(), any());
        verify(repositoryClient, never()).addReaction(anyString(), anyString(), any(CommentId.class), anyString());
    }

    @Test
    void handleReviewSubmitted_botAccountUnresolvable_answersNothingAndDoesNotThrow() {
        // Without the bot's account its own comments cannot be told apart, so none is answered.
        // Most submitted reviews are not meant for the bot, so this does not fail the run either.
        codeReviewService = new CodeReviewService(repositoryClient, aiClient,
                sessionService, owner -> {
                    throw new IllegalStateException("provider down");
                }, new ReviewConfigProperties(), SESSION_PROMPT_KEY, TEST_PROMPT,
                120000, 8, 60000, "", null);
        WebhookPayload payload = createReviewSubmittedPayload();
        GiteaReview review = new GiteaReview();
        review.setId(10L);
        when(repositoryClient.getReviews("testowner", "testrepo", 2L)).thenReturn(List.of(review));
        GiteaReviewComment humanComment = new GiteaReviewComment();
        humanComment.setId(CommentId.NumericCommentId.of(201L));
        humanComment.setBody("@ai_bot why is this needed?");
        when(repositoryClient.getReviewComments("testowner", "testrepo", 2L, 10L))
                .thenReturn(List.of(humanComment));

        assertDoesNotThrow(() -> codeReviewService.handleReviewSubmitted(payload, null));

        verify(sessionService, never()).getOrCreateSession(any(), any(), any(), any());
        verify(aiClient, never()).chat(anyList(), anyString(), eq(List.of()), anyString(), any());
    }

    @Test
    void reviewPullRequest_botWithResponseLanguage_postsTheFixedTextsInThatLanguage() {
        codeReviewService = new CodeReviewService(repositoryClient, aiClient,
                sessionService, BOT_ACCOUNT, new ReviewConfigProperties(), SESSION_PROMPT_KEY, TEST_PROMPT,
                12, 2, 60000, "", "pl");
        WebhookPayload payload = createTestPayload();
        ReviewSession session = new ReviewSession("testowner", "testrepo", 1L, null);
        when(sessionService.getOrCreateSession("testowner", "testrepo", 1L, SESSION_PROMPT_KEY)).thenReturn(session);
        when(sessionService.addMessage(any(), anyString(), anyString())).thenReturn(session);
        // Three lines of 10 characters in chunks of at most 12: two chunks, the rest is cut off.
        when(repositoryClient.getPullRequestDiff("testowner", "testrepo", 1L))
                .thenReturn("aaaaaaaaaa\nbbbbbbbbbb\ncccccccccc");
        when(aiClient.chat(eq(List.of()), anyString(), eq(List.of()), eq(TEST_PROMPT), any()))
                .thenReturn(new ChatTurn("", List.of(), StopReason.MAX_TOKENS, 0L, 0L))
                .thenThrow(new IllegalStateException("HTTP 500"));

        codeReviewService.reviewPullRequest(payload, null, PostReviewAction.NONE);

        ArgumentCaptor<String> comment = ArgumentCaptor.forClass(String.class);
        verify(repositoryClient).postReview(eq("testowner"), eq("testrepo"), eq(1L), comment.capture(), eq(PostReviewAction.NONE));
        assertThat(comment.getValue())
                .startsWith("## 🤖 " + BotLanguages.text("pl", "review.classic.title") + "\n\n")
                .contains("### " + BotLanguages.text("pl", "review.classic.chunk", "1", "2"))
                .contains("⚠️ *" + BotLanguages.text("pl", "review.classic.emptyReview") + "*")
                .contains("_" + BotLanguages.text("pl", "review.classic.tokenBudgetHint") + "_")
                .contains("_" + BotLanguages.text("pl", "review.classic.chunkFailed", "HTTP 500") + "_")
                .contains(BotLanguages.text("pl", "review.classic.chunksFailed", "1", "2"))
                .contains(BotLanguages.text("pl", "review.classic.truncated", "2"))
                .endsWith("\n\n---\n*" + BotLanguages.text("pl", "review.classic.footer") + "*")
                .doesNotContain("AI Code Review", "Diff chunk", "could not be generated", "token budget",
                        "could not be reviewed", "review is incomplete", "Automated review");
    }

    @Test
    void reviewPullRequest_firstReview_appendsTaskSuggestionsBeforeFooter() {
        codeReviewService = new CodeReviewService(repositoryClient, aiClient,
                sessionService, BOT_ACCOUNT, new ReviewConfigProperties(), SESSION_PROMPT_KEY, TEST_PROMPT,
                120000, 8, 60000, "", null, taskSuggestionClient);
        WebhookPayload payload = createTestPayload();
        ReviewSession session = new ReviewSession("testowner", "testrepo", 1L, null);
        when(sessionService.getOrCreateSession("testowner", "testrepo", 1L, SESSION_PROMPT_KEY)).thenReturn(session);
        when(sessionService.addMessage(any(), anyString(), anyString())).thenReturn(session);
        when(repositoryClient.getPullRequestDiff("testowner", "testrepo", 1L))
                .thenReturn("diff --git a/file.txt b/file.txt\n+new line");
        when(aiClient.chat(eq(List.of()), anyString(), eq(List.of()), eq(TEST_PROMPT), any()))
                .thenReturn(ChatTurn.text("Looks good!"));
        when(taskSuggestionClient.fetch("testowner/testrepo", 1L)).thenReturn(List.of(
                new TaskSuggestion("Task title", "Orders", "Checkout matches",
                        "https://insightall.example.com/#/task-associations/confirm/tok")));

        codeReviewService.reviewPullRequest(payload, null, PostReviewAction.NONE);

        ArgumentCaptor<String> comment = ArgumentCaptor.forClass(String.class);
        verify(repositoryClient).postReview(eq("testowner"), eq("testrepo"), eq(1L), comment.capture(),
                eq(PostReviewAction.NONE));
        String body = comment.getValue();
        assertThat(body)
                .contains("Looks good!")
                .contains("\n\n---\n\n### Related tasks\n\n")
                .contains("- **Task title** — Orders: Checkout matches — [Review and confirm]"
                        + "(https://insightall.example.com/#/task-associations/confirm/tok)")
                .endsWith("\n\n---\n*Automated review by AI Git Bot*");
        assertThat(body.indexOf("### Related tasks")).isGreaterThan(body.indexOf("Looks good!"));
        assertThat(body.indexOf("### Related tasks")).isLessThan(body.indexOf("Automated review by AI Git Bot"));
        verify(taskSuggestionClient).fetch("testowner/testrepo", 1L);
    }

    @Test
    void reviewPullRequest_laterPushReview_doesNotRequestOrAppendTaskSuggestions() {
        codeReviewService = new CodeReviewService(repositoryClient, aiClient,
                sessionService, BOT_ACCOUNT, new ReviewConfigProperties(), SESSION_PROMPT_KEY, TEST_PROMPT,
                120000, 8, 60000, "", null, taskSuggestionClient);
        WebhookPayload payload = createTestPayload();
        ReviewSession session = new ReviewSession("testowner", "testrepo", 1L, null);
        session.addMessage("user", "Earlier question");
        session.addMessage("assistant", "Earlier review");
        when(sessionService.getOrCreateSession("testowner", "testrepo", 1L, SESSION_PROMPT_KEY)).thenReturn(session);
        when(sessionService.addMessage(any(), anyString(), anyString())).thenReturn(session);
        when(sessionService.toAiMessages(session)).thenReturn(List.of(
                AiMessage.builder().role("user").content("Earlier question").build()));
        when(repositoryClient.getPullRequestDiff("testowner", "testrepo", 1L))
                .thenReturn("new diff content");
        when(aiClient.chat(anyList(), anyString(), eq(List.of()), eq(TEST_PROMPT), any()))
                .thenReturn(ChatTurn.text("Updated review"));

        codeReviewService.reviewPullRequest(payload, null, PostReviewAction.NONE);

        ArgumentCaptor<String> comment = ArgumentCaptor.forClass(String.class);
        verify(repositoryClient).postReview(eq("testowner"), eq("testrepo"), eq(1L), comment.capture(),
                eq(PostReviewAction.NONE));
        assertThat(comment.getValue())
                .contains("Updated review")
                .doesNotContain("Related tasks", "Review and confirm");
        verify(taskSuggestionClient, never()).fetch(anyString(), anyLong());
    }

    @Test
    void reviewPullRequest_taskSuggestionFailure_doesNotFailReview() {
        codeReviewService = new CodeReviewService(repositoryClient, aiClient,
                sessionService, BOT_ACCOUNT, new ReviewConfigProperties(), SESSION_PROMPT_KEY, TEST_PROMPT,
                120000, 8, 60000, "", null, taskSuggestionClient);
        WebhookPayload payload = createTestPayload();
        ReviewSession session = new ReviewSession("testowner", "testrepo", 1L, null);
        when(sessionService.getOrCreateSession("testowner", "testrepo", 1L, SESSION_PROMPT_KEY)).thenReturn(session);
        when(sessionService.addMessage(any(), anyString(), anyString())).thenReturn(session);
        when(repositoryClient.getPullRequestDiff("testowner", "testrepo", 1L))
                .thenReturn("diff --git a/file.txt b/file.txt\n+new line");
        when(aiClient.chat(eq(List.of()), anyString(), eq(List.of()), eq(TEST_PROMPT), any()))
                .thenReturn(ChatTurn.text("Looks good!"));
        when(taskSuggestionClient.fetch("testowner/testrepo", 1L))
                .thenThrow(new IllegalStateException("InsightAll down"));

        codeReviewService.reviewPullRequest(payload, null, PostReviewAction.NONE);

        ArgumentCaptor<String> comment = ArgumentCaptor.forClass(String.class);
        verify(repositoryClient).postReview(eq("testowner"), eq("testrepo"), eq(1L), comment.capture(),
                eq(PostReviewAction.NONE));
        assertThat(comment.getValue())
                .contains("Looks good!")
                .doesNotContain("Related tasks");
    }

    @Test
    void handleBotCommand_neverRequestsOrAppendsTaskSuggestions() {
        codeReviewService = new CodeReviewService(repositoryClient, aiClient,
                sessionService, BOT_ACCOUNT, new ReviewConfigProperties(), SESSION_PROMPT_KEY, TEST_PROMPT,
                120000, 8, 60000, "", null, taskSuggestionClient);
        WebhookPayload payload = createCommentPayload("@ai_bot hello");
        ReviewSession session = new ReviewSession("testowner", "testrepo", 1L, null);
        when(sessionService.getOrCreateSession("testowner", "testrepo", 1L, SESSION_PROMPT_KEY)).thenReturn(session);
        when(sessionService.addMessage(any(), anyString(), anyString())).thenReturn(session);
        when(sessionService.toAiMessages(session)).thenReturn(List.of(
                AiMessage.builder().role("user").content("@ai_bot hello").build()));
        when(repositoryClient.getPullRequestDiff("testowner", "testrepo", 1L))
                .thenReturn("diff --git a/file.txt b/file.txt\n+new line");
        when(aiClient.chat(anyList(), anyString(), eq(List.of()), eq(TEST_PROMPT), any()))
                .thenReturn(ChatTurn.text("Answer"));

        codeReviewService.handleBotCommand(payload, null);

        ArgumentCaptor<String> comment = ArgumentCaptor.forClass(String.class);
        verify(repositoryClient).postPullRequestComment(eq("testowner"), eq("testrepo"), eq(1L), comment.capture());
        assertThat(comment.getValue())
                .contains("Answer")
                .doesNotContain("Related tasks", "Review and confirm");
        verify(taskSuggestionClient, never()).fetch(anyString(), anyLong());
    }

    @Test
    void formatBotResponse_botWithResponseLanguage_usesThatLanguage() {
        codeReviewService = new CodeReviewService(repositoryClient, aiClient,
                sessionService, BOT_ACCOUNT, new ReviewConfigProperties(), SESSION_PROMPT_KEY, TEST_PROMPT,
                120000, 8, 60000, "", "pl");

        assertThat(codeReviewService.formatBotResponse("odpowiedź"))
                .isEqualTo("## 🤖 " + BotLanguages.text("pl", "review.classic.responseTitle") + "\n\nodpowiedź"
                        + "\n\n---\n*" + BotLanguages.text("pl", "review.classic.responseFooter") + "*")
                .doesNotContain("Bot Response", "Response by");
    }

    private WebhookPayload createTestPayload() {
        WebhookPayload payload = new WebhookPayload();

        WebhookPayload.PullRequest pr = new WebhookPayload.PullRequest();
        pr.setNumber(1L);
        pr.setTitle("Test PR");
        pr.setBody("Test body");
        WebhookPayload.Head head = new WebhookPayload.Head();
        head.setRef("feature-branch");
        pr.setHead(head);
        payload.setPullRequest(pr);

        WebhookPayload.Owner owner = new WebhookPayload.Owner();
        owner.setLogin("testowner");

        WebhookPayload.Repository repository = new WebhookPayload.Repository();
        repository.setName("testrepo");
        repository.setFullName("testowner/testrepo");
        repository.setOwner(owner);
        payload.setRepository(repository);

        return payload;
    }

    private WebhookPayload createCommentPayload(String body) {
        WebhookPayload payload = new WebhookPayload();

        WebhookPayload.Comment comment = new WebhookPayload.Comment();
        comment.setId(CommentId.NumericCommentId.of(42L));
        comment.setBody(body);
        WebhookPayload.Owner commentUser = new WebhookPayload.Owner();
        commentUser.setLogin("testuser");
        comment.setUser(commentUser);
        payload.setComment(comment);

        WebhookPayload.Issue issue = new WebhookPayload.Issue();
        issue.setNumber(1L);
        issue.setTitle("Test PR");
        issue.setBody("Test body");
        issue.setPullRequest(new WebhookPayload.IssuePullRequest());
        payload.setIssue(issue);

        WebhookPayload.Owner owner = new WebhookPayload.Owner();
        owner.setLogin("testowner");

        WebhookPayload.Repository repository = new WebhookPayload.Repository();
        repository.setName("testrepo");
        repository.setFullName("testowner/testrepo");
        repository.setOwner(owner);
        payload.setRepository(repository);

        return payload;
    }

    private WebhookPayload createInlineCommentPayload(String body, String path, String diffHunk, Integer line) {
        WebhookPayload payload = createCommentPayload(body);
        payload.getComment().setId(CommentId.NumericCommentId.of(55L));
        payload.getComment().setPath(path);
        payload.getComment().setDiffHunk(diffHunk);
        payload.getComment().setLine(line);
        return payload;
    }

    private WebhookPayload createReviewSubmittedPayload() {
        WebhookPayload payload = new WebhookPayload();

        WebhookPayload.PullRequest pr = new WebhookPayload.PullRequest();
        pr.setNumber(2L);
        pr.setTitle("Test PR");
        pr.setBody("Test body");
        WebhookPayload.Head head = new WebhookPayload.Head();
        head.setRef("feature-branch");
        pr.setHead(head);
        payload.setPullRequest(pr);

        WebhookPayload.Review review = new WebhookPayload.Review();
        review.setType("pull_request_review_comment");
        review.setContent("");
        payload.setReview(review);

        WebhookPayload.Owner sender = new WebhookPayload.Owner();
        sender.setLogin("tom");
        payload.setSender(sender);

        WebhookPayload.Owner owner = new WebhookPayload.Owner();
        owner.setLogin("testowner");

        WebhookPayload.Repository repository = new WebhookPayload.Repository();
        repository.setName("testrepo");
        repository.setFullName("testowner/testrepo");
        repository.setOwner(owner);
        payload.setRepository(repository);

        return payload;
    }

    @Test
    void reviewPullRequest_emptyReview_fallsBackToWarning() {
        WebhookPayload payload = createTestPayload();
        ReviewSession session = new ReviewSession("testowner", "testrepo", 1L, null);

        when(sessionService.getOrCreateSession("testowner", "testrepo", 1L, SESSION_PROMPT_KEY)).thenReturn(session);
        when(sessionService.addMessage(any(), anyString(), anyString())).thenReturn(session);
        when(repositoryClient.getPullRequestDiff("testowner", "testrepo", 1L))
                .thenReturn("diff --git a/file.txt b/file.txt\n+new line");
        when(aiClient.chat(eq(List.of()), anyString(), eq(List.of()), eq(TEST_PROMPT), any()))
                .thenReturn(ChatTurn.text(""));

        codeReviewService.reviewPullRequest(payload, null, PostReviewAction.NONE);

        verify(repositoryClient).postReview(
                eq("testowner"), eq("testrepo"), eq(1L), contains("was empty or could not be generated"), eq(PostReviewAction.NONE));
        verify(sessionService).addMessage(eq(session), eq("user"), contains("Test PR"));
        verify(sessionService).addMessage(eq(session), eq("assistant"), contains("was empty or could not be generated"));
    }

    @Test
    void handleBotCommand_emptyResponse_fallsBackToWarning() {
        WebhookPayload payload = createCommentPayload("@ai_bot explain this");
        ReviewSession session = new ReviewSession("testowner", "testrepo", 1L, null);
        session.addMessage("user", "Initial context");
        session.addMessage("assistant", "Initial review");

        when(sessionService.getOrCreateSession("testowner", "testrepo", 1L, SESSION_PROMPT_KEY)).thenReturn(session);
        when(sessionService.addMessage(any(), anyString(), anyString())).thenReturn(session);
        when(sessionService.toAiMessages(session)).thenReturn(List.of(
                AiMessage.builder().role("user").content("Initial context").build(),
                AiMessage.builder().role("assistant").content("Initial review").build()
        ));
        when(repositoryClient.getPullRequestDiff("testowner", "testrepo", 1L))
                .thenReturn("");
        when(aiClient.chat(anyList(), eq("@ai_bot explain this"), eq(List.of()), eq(TEST_PROMPT), any()))
                .thenReturn(ChatTurn.text(""));

        codeReviewService.handleBotCommand(payload, null);

        verify(repositoryClient).addReaction("testowner", "testrepo", CommentId.NumericCommentId.of(42L), "eyes");
        verify(repositoryClient).postPullRequestComment(eq("testowner"), eq("testrepo"), eq(1L), contains("was empty or could not be generated"));
        verify(sessionService).addMessage(eq(session), eq("user"), eq("@ai_bot explain this"));
        verify(sessionService).addMessage(eq(session), eq("assistant"), contains("was empty or could not be generated"));
    }

    @Test
    void handleInlineComment_emptyResponse_fallsBackToWarning() {
        WebhookPayload payload = createInlineCommentPayload(
                "@ai_bot explain this", "src/main/java/Foo.java",
                "@@ -10,7 +10,7 @@\n code context", 15);
        ReviewSession session = new ReviewSession("testowner", "testrepo", 1L, null);
        session.addMessage("user", "Initial context");
        session.addMessage("assistant", "Initial review");

        when(sessionService.getOrCreateSession("testowner", "testrepo", 1L, SESSION_PROMPT_KEY)).thenReturn(session);
        when(sessionService.addMessage(any(), anyString(), anyString())).thenReturn(session);
        when(sessionService.toAiMessages(session)).thenReturn(List.of(
                AiMessage.builder().role("user").content("Initial context").build(),
                AiMessage.builder().role("assistant").content("Initial review").build()
        ));
        when(aiClient.chat(anyList(), contains("src/main/java/Foo.java"), eq(List.of()), eq(TEST_PROMPT), any()))
                .thenReturn(ChatTurn.text(""));

        codeReviewService.handleInlineComment(payload, null);

        verify(repositoryClient).addReaction("testowner", "testrepo", CommentId.NumericCommentId.of(55L), "eyes");
        verify(repositoryClient).postInlineReviewComment(
                eq("testowner"), eq("testrepo"), eq(1L),
                eq("src/main/java/Foo.java"), eq(15),
                contains("was empty or could not be generated"));
        verify(sessionService).addMessage(eq(session), eq("user"), contains("src/main/java/Foo.java"));
        verify(sessionService).addMessage(eq(session), eq("assistant"), contains("was empty or could not be generated"));
    }
}
