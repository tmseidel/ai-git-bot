package org.remus.giteabot.agent;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.remus.giteabot.agent.session.AgentSessionService;
import org.remus.giteabot.agent.session.entity.AgentSession;
import org.remus.giteabot.agent.tools.ToolCatalog;
import org.remus.giteabot.agent.tools.ToolExecutionService;
import org.remus.giteabot.agent.validation.Workspace;
import org.remus.giteabot.agent.validation.WorkspaceService;
import org.remus.giteabot.agent.tools.model.ToolResult;
import org.remus.giteabot.agent.validation.model.WorkspaceResult;
import org.remus.giteabot.ai.AiClient;
import org.remus.giteabot.ai.model.AiMessage;
import org.remus.giteabot.ai.model.ChatTurn;
import org.remus.giteabot.ai.model.StopReason;
import org.remus.giteabot.ai.model.ToolCall;
import org.remus.giteabot.config.AgentConfigProperties;
import org.remus.giteabot.ai.TestAuditRuns;
import org.remus.giteabot.config.BotLanguages;
import org.remus.giteabot.config.PromptService;
import org.remus.giteabot.event.model.WebhookPayload;
import org.remus.giteabot.mcp.McpOrchestrationService;
import org.remus.giteabot.mcp.McpToolCatalog;
import org.remus.giteabot.mcp.McpToolDefinition;
import org.remus.giteabot.repository.RepositoryApiClient;
import org.remus.giteabot.repository.RepositoryPlatform;
import org.remus.giteabot.repository.TestPlatforms;
import org.remus.giteabot.repository.model.CommentId;
import org.remus.giteabot.repository.model.IssueAuthor;
import org.remus.giteabot.repository.model.IssueComment;
import org.remus.giteabot.repository.model.IssueDetails;
import org.remus.giteabot.repository.model.RepositoryTreeEntry;
import org.remus.giteabot.repository.model.RepositoryUser;
import org.remus.giteabot.workflowrun.WorkflowRunCancelledException;
import tools.jackson.databind.node.JsonNodeFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.anyBoolean;
import static org.mockito.Mockito.anyInt;
import static org.mockito.Mockito.anyList;
import static org.mockito.Mockito.anyString;
import static org.mockito.Mockito.argThat;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.contains;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.isNull;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.startsWith;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class IssueImplementationServiceTest {

    @Mock private RepositoryApiClient repositoryClient;
    private RepositoryPlatform repositoryPlatform;
    @Mock private AiClient aiClient;
    @Mock private PromptService promptService;
    @Mock private AgentSessionService sessionService;
    @Mock private ToolExecutionService toolExecutionService;
    @Mock private WorkspaceService workspaceService;
    @Mock private Workspace workspace;
    @Mock private McpOrchestrationService mcpOrchestrationService;
    private ToolCatalog toolCatalog;

    private IssueImplementationService service;


    @BeforeEach
    void setUp() {
        repositoryPlatform = TestPlatforms.of(repositoryClient);
        AgentConfigProperties agentConfig = new AgentConfigProperties();
        agentConfig.setEnabled(true);
        agentConfig.setMaxFiles(10);
        agentConfig.setBranchPrefix("ai-agent/");
        // Real catalog – classification (is*Tool, name lists) is no longer mocked.
        // TES is mocked only for execution methods.
        toolCatalog = new ToolCatalog(agentConfig);
        IssueImplementationContext context = new IssueImplementationContext(
                repositoryPlatform, aiClient, null, null, null, McpToolCatalog.empty(), null, 200_000, null);
        service = new IssueImplementationService(context, collaborators(agentConfig));

        lenient().when(workspace.hasUncommittedChanges()).thenReturn(true);
        lenient().when(workspace.contentFingerprint()).thenReturn(Optional.of("tree"));
        // createSession returns a managed entity with an id in production; stub it
        // so the AgentRunContext carries a non-null, identified session.
        lenient().when(sessionService.createSession(anyString(), anyString(), any(), anyString()))
                .thenAnswer(inv -> {
                    AgentSession created = new AgentSession(
                            inv.getArgument(0), inv.getArgument(1), inv.getArgument(2), inv.getArgument(3));
                    created.setId(1L);
                    return created;
                });
    }

    // ---- handleIssueAssigned tests ----

    @Test
    void handleIssueAssigned_successfulFlow_writesFileAndValidates() {
        WebhookPayload payload = createIssuePayload();

        when(repositoryClient.getDefaultBranch("testowner", "testrepo")).thenReturn("main");
        when(repositoryClient.getRepositoryTree("testowner", "testrepo", "main"))
                .thenReturn(List.of(new RepositoryTreeEntry("README.md", RepositoryTreeEntry.Type.FILE)));
        when(repositoryClient.getIssueComments("testowner", "testrepo", 42L))
                .thenReturn(List.of(
                        comment(null, "alice", "Please keep backward compatibility"),
                        comment(null, "bob", "Also add a migration note")));
        when(promptService.getSystemPrompt("agent")).thenReturn("You are an agent");
        when(workspaceService.prepareWorkspace(eq(repositoryPlatform), eq("testowner"), eq("testrepo"),
                eq("main"), isNull()))
                .thenReturn(WorkspaceResult.success(workspace));

        // AI implementation response with write-file + mvn (single loop call now —
        // the previous "Step 1: which files do you need?" pre-loop turn was folded
        // into the AgentLoop in 2026-05; the strategy still supports context-only
        // rounds, but tests only need to stub the meaningful turns).
        String implResponse = """
                ```json
                {
                  "summary": "Implemented the feature",
                  "runTools": [
                    {"id": "a1b2c3d4-1111-2222-3333-444455556666", "tool": "write-file", "args": ["src/Feature.java", "public class Feature {}"]},
                    {"id": "b2c3d4e5-2222-3333-4444-555566667777", "tool": "mvn", "args": ["compile", "-q", "-B"]}
                  ]
                }
                ```
                """;
        when(aiClient.chat(anyList(), anyString(), eq(List.of()), anyString(), anyInt()))
                .thenReturn(ChatTurn.text(implResponse));

        // write-file is a file tool → executeFileTool
        when(toolExecutionService.executeFileTool(eq(workspace), eq("write-file"), anyList()))
                .thenReturn(new ToolResult(true, 0, "File written: src/Feature.java", ""));
        when(toolExecutionService.executeTool(eq(workspace), eq("mvn"), anyList()))
                .thenReturn(new ToolResult(true, 0, "BUILD SUCCESS", ""));

        when(workspace.commitAndPush(eq("ai-agent/issue-42"),
                anyString(), eq(true)))
                .thenReturn(true);
        when(repositoryClient.createPullRequest(eq("testowner"), eq("testrepo"), anyString(), anyString(),
                eq("ai-agent/issue-42"), eq("main"))).thenReturn(1L);

        service.handleIssueAssigned(payload);

        // Workspace cloned once
        verify(workspaceService).prepareWorkspace(
                eq(repositoryPlatform), eq("testowner"), eq("testrepo"), eq("main"), isNull());
        // write-file executed
        verify(toolExecutionService).executeFileTool(eq(workspace), eq("write-file"),
                eq(List.of("src/Feature.java", "public class Feature {}")));
        // mvn compile executed
        verify(toolExecutionService).executeTool(eq(workspace), eq("mvn"),
                eq(List.of("compile", "-q", "-B")));
        // Committed and pushed
        verify(workspace).commitAndPush(eq("ai-agent/issue-42"),
                anyString(), eq(true));
        // PR created
        verify(repositoryClient).createPullRequest(eq("testowner"), eq("testrepo"), anyString(), anyString(),
                eq("ai-agent/issue-42"), eq("main"));
        // workspace cleaned up
        verify(workspace).close();
        // at least 2 comments posted
        verify(repositoryClient, atLeast(2)).postIssueComment(eq("testowner"), eq("testrepo"), eq(42L), anyString());
        ArgumentCaptor<String> promptCaptor = ArgumentCaptor.forClass(String.class);
        verify(aiClient, times(1)).chat(anyList(), promptCaptor.capture(), eq(List.of()), anyString(), anyInt());
        assertThat(promptCaptor.getAllValues().getFirst()).contains("Please keep backward compatibility");
        assertThat(promptCaptor.getAllValues().getFirst()).contains("Also add a migration note");
    }

    @Test
    void resolveMergeConflicts_runsTheCodingLoopInAnUnsavedSessionWithoutBranchOrPullRequest() {
        when(promptService.getSystemPrompt("agent")).thenReturn("You are an agent");
        when(aiClient.chat(anyList(), anyString(), eq(List.of()), anyString(), anyInt()))
                .thenReturn(ChatTurn.text("""
                        ```json
                        {
                          "summary": "Kept the renamed call and the new argument",
                          "runTools": [
                            {"id": "w1", "tool": "write-file", "args": ["src/Feature.java", "public class Feature {}"]},
                            {"id": "v1", "tool": "mvn", "args": ["compile", "-q", "-B"]}
                          ]
                        }
                        ```
                        """));
        when(toolExecutionService.executeFileTool(eq(workspace), eq("write-file"), anyList()))
                .thenReturn(new ToolResult(true, 0, "File written: src/Feature.java", ""));
        when(toolExecutionService.executeTool(eq(workspace), eq("mvn"), anyList()))
                .thenReturn(new ToolResult(true, 0, "BUILD SUCCESS", ""));

        IssueImplementationService.PullRequestEditResult result = service.resolveMergeConflicts(
                workspace, "testowner", "testrepo", 7L, "Add feature", "feature", "Resolve the merge conflicts.");

        assertThat(result.success()).isTrue();
        assertThat(result.summary()).isEqualTo("Kept the renamed call and the new argument");
        ArgumentCaptor<String> prompt = ArgumentCaptor.forClass(String.class);
        verify(aiClient).chat(anyList(), prompt.capture(), eq(List.of()), anyString(), anyInt());
        assertThat(prompt.getValue()).startsWith("Resolve the merge conflicts.");
        verify(toolExecutionService).executeTool(eq(workspace), eq("mvn"), anyList());
        verify(sessionService, never()).createSession(anyString(), anyString(), any(), anyString());
        verify(sessionService, never()).setStatus(any(), any());
        verify(workspace, never()).commitAndPush(anyString(), anyString(), anyBoolean());
        verify(repositoryClient, never()).createPullRequest(any(), any(), any(), any(), any(), any());
    }

    @Test
    void handleIssueAssigned_reportsTheWholeRunInOneStatusCommentWithoutFixedValidationErrors() {
        WebhookPayload payload = createIssuePayload();
        CommentId statusId = CommentId.NumericCommentId.of(77L);
        when(repositoryClient.postIssueComment(eq("testowner"), eq("testrepo"), eq(42L), startsWith("## 🤖")))
                .thenReturn(statusId);
        when(repositoryClient.getDefaultBranch("testowner", "testrepo")).thenReturn("main");
        when(repositoryClient.getRepositoryTree("testowner", "testrepo", "main")).thenReturn(List.of());
        when(promptService.getSystemPrompt("agent")).thenReturn("You are an agent");
        when(workspaceService.prepareWorkspace(eq(repositoryPlatform), any(), any(), any(), any()))
                .thenReturn(WorkspaceResult.success(workspace));
        when(aiClient.chat(anyList(), anyString(), eq(List.of()), anyString(), anyInt()))
                .thenReturn(ChatTurn.text("""
                        ```json
                        {"summary": "First try", "runTools": [
                          {"id": "w1", "tool": "write-file", "args": ["src/Feature.java", "broken"]},
                          {"id": "v1", "tool": "mvn", "args": ["compile"]}
                        ]}
                        ```
                        """), ChatTurn.text("""
                        ```json
                        {"summary": "Fixed the syntax error", "runTools": [
                          {"id": "w2", "tool": "write-file", "args": ["src/Feature.java", "public class Feature {}"]},
                          {"id": "v2", "tool": "mvn", "args": ["compile"]}
                        ]}
                        ```
                        """));
        when(toolExecutionService.executeFileTool(eq(workspace), eq("write-file"), anyList()))
                .thenReturn(new ToolResult(true, 0, "File written", ""));
        when(toolExecutionService.executeTool(eq(workspace), eq("mvn"), anyList()))
                .thenReturn(new ToolResult(false, 1, "", "COMPILATION ERROR"))
                .thenReturn(new ToolResult(true, 0, "BUILD SUCCESS", ""));
        when(workspace.commitAndPush(eq("ai-agent/issue-42"), anyString(), eq(true))).thenReturn(true);
        when(repositoryClient.createPullRequest(any(), any(), any(), any(), any(), any())).thenReturn(5L);

        service.handleIssueAssigned(payload);

        // One status comment, edited for every later work item; the result is its own comment.
        verify(repositoryClient, times(1)).postIssueComment(eq("testowner"), eq("testrepo"), eq(42L),
                startsWith("## 🤖"));
        verify(repositoryClient).postIssueComment(eq("testowner"), eq("testrepo"), eq(42L),
                contains("Implementation complete"));
        verify(repositoryClient, times(2)).postIssueComment(eq("testowner"), eq("testrepo"), eq(42L), anyString());
        ArgumentCaptor<String> edits = ArgumentCaptor.forClass(String.class);
        verify(repositoryClient, atLeast(3)).updateIssueComment(eq("testowner"), eq("testrepo"), eq(42L),
                eq(statusId), edits.capture());
        assertThat(edits.getValue())
                .contains("**State:** ✅ Completed")
                .contains("🚀 I've been assigned to this issue")
                .contains("First try")
                .contains("Fixed the syntax error")
                .contains("✅ **Validation passed**: mvn compile")
                .doesNotContain("COMPILATION ERROR");
        assertThat(edits.getAllValues()).noneMatch(body -> body.contains("COMPILATION ERROR"));
    }

    @Test
    void resolveMergeConflicts_showsTheUnfixedValidationErrorInTheStatusCommentOnThePullRequest() {
        CommentId statusId = CommentId.NumericCommentId.of(78L);
        when(repositoryClient.postPullRequestComment(eq("testowner"), eq("testrepo"), eq(7L), anyString()))
                .thenReturn(statusId);
        when(promptService.getSystemPrompt("agent")).thenReturn("You are an agent");
        when(aiClient.chat(anyList(), anyString(), eq(List.of()), anyString(), anyInt()))
                .thenReturn(ChatTurn.text("""
                        ```json
                        {"summary": "try", "runTools": [
                          {"id": "w1", "tool": "write-file", "args": ["src/Feature.java", "broken"]},
                          {"id": "v1", "tool": "mvn", "args": ["compile"]}
                        ]}
                        ```
                        """));
        when(toolExecutionService.executeFileTool(eq(workspace), eq("write-file"), anyList()))
                .thenReturn(new ToolResult(true, 0, "File written", ""));
        when(toolExecutionService.executeTool(eq(workspace), eq("mvn"), anyList()))
                .thenReturn(new ToolResult(false, 1, "", "COMPILATION ERROR"));

        service.resolveMergeConflicts(workspace, "testowner", "testrepo", 7L, "Add feature", "feature",
                "Resolve the merge conflicts.");

        verify(repositoryClient, times(1)).postPullRequestComment(eq("testowner"), eq("testrepo"), eq(7L),
                anyString());
        verify(repositoryClient, never()).postIssueComment(any(), any(), any(), any());
        ArgumentCaptor<String> edits = ArgumentCaptor.forClass(String.class);
        verify(repositoryClient, atLeastOnce()).updatePullRequestComment(eq("testowner"), eq("testrepo"),
                eq(7L), eq(statusId), edits.capture());
        assertThat(edits.getValue())
                .contains("**State:** ❌ Failed")
                .contains("### ❌ Validation errors the agent could not fix")
                .contains("**`mvn compile`** — exit code 1")
                .contains("COMPILATION ERROR");
        assertThat(edits.getAllValues().subList(0, edits.getAllValues().size() - 1))
                .noneMatch(body -> body.contains("COMPILATION ERROR"));
    }

    @Test
    void resolveMergeConflicts_failingValidationIsNotASuccess() {
        when(promptService.getSystemPrompt("agent")).thenReturn("You are an agent");
        when(aiClient.chat(anyList(), anyString(), eq(List.of()), anyString(), anyInt()))
                .thenReturn(ChatTurn.text("""
                        ```json
                        {"summary": "try", "runTools": [
                          {"id": "w1", "tool": "write-file", "args": ["src/Feature.java", "broken"]},
                          {"id": "v1", "tool": "mvn", "args": ["compile"]}
                        ]}
                        ```
                        """));
        when(toolExecutionService.executeFileTool(eq(workspace), eq("write-file"), anyList()))
                .thenReturn(new ToolResult(true, 0, "File written", ""));
        when(toolExecutionService.executeTool(eq(workspace), eq("mvn"), anyList()))
                .thenReturn(new ToolResult(false, 1, "", "COMPILATION ERROR"));

        IssueImplementationService.PullRequestEditResult result = service.resolveMergeConflicts(
                workspace, "testowner", "testrepo", 7L, "Add feature", "feature", "Resolve the merge conflicts.");

        assertThat(result.success()).isFalse();
        verify(workspace, never()).commitAndPush(anyString(), anyString(), anyBoolean());
    }

    @Test
    void fixReviewFindings_appliesTheBotsIssueImplementationPromptAndNamesItInTheKickoff() {
        AgentConfigProperties agentConfig = new AgentConfigProperties();
        agentConfig.setEnabled(true);
        IssueImplementationService configured = new IssueImplementationService(new IssueImplementationContext(
                repositoryPlatform, aiClient, "Always add Javadoc to public methods.", null, null,
                McpToolCatalog.empty(), null, 200_000, null), collaborators(agentConfig));
        when(aiClient.chat(anyList(), anyString(), eq(List.of()), anyString(), anyInt()))
                .thenReturn(ChatTurn.text("""
                        ```json
                        {"summary": "Guarded the null case", "runTools": [
                          {"id": "w1", "tool": "write-file", "args": ["src/Feature.java", "public class Feature {}"]},
                          {"id": "v1", "tool": "mvn", "args": ["compile"]}
                        ]}
                        ```
                        """));
        when(toolExecutionService.executeFileTool(eq(workspace), eq("write-file"), anyList()))
                .thenReturn(new ToolResult(true, 0, "File written", ""));
        when(toolExecutionService.executeTool(eq(workspace), eq("mvn"), anyList()))
                .thenReturn(new ToolResult(true, 0, "BUILD SUCCESS", ""));

        IssueImplementationService.PullRequestEditResult result = configured.fixReviewFindings(
                workspace, "testowner", "testrepo", 7L, "Add feature", "feature", "Fix O12-F3.");

        assertThat(result.success()).isTrue();
        ArgumentCaptor<String> kickoff = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> systemPrompt = ArgumentCaptor.forClass(String.class);
        verify(aiClient).chat(anyList(), kickoff.capture(), eq(List.of()), systemPrompt.capture(), anyInt());
        assertThat(systemPrompt.getValue()).contains("Always add Javadoc to public methods.");
        assertThat(kickoff.getValue()).startsWith("Fix O12-F3.")
                .contains(IssueImplementationService.PULL_REQUEST_EDIT_RULES);
        verify(promptService, never()).getSystemPrompt("agent");
        verify(workspace, never()).commitAndPush(anyString(), anyString(), anyBoolean());
    }

    @Test
    void handleIssueAssigned_excludesBotAuthoredIssueCommentsFromPromptContext() {
        // The bot's comments are recognised by the id of the account the platform reports.
        when(repositoryClient.getAuthenticatedUser(any()))
                .thenReturn(new RepositoryUser("7", "ai_bot", null, null, null));

        String prompt = implementationPromptFor(List.of(
                comment("7", "ai_bot", "🤖 **AI Agent**: I've been assigned to this issue."),
                comment("8", "alice", "Human clarification that must be implemented")));

        assertThat(prompt).contains("Human clarification that must be implemented");
        assertThat(prompt).doesNotContain("I've been assigned to this issue");
    }

    @Test
    void handleIssueAssigned_unresolvableBotAccount_keepsAllIssueComments() {
        when(repositoryClient.getAuthenticatedUser(any())).thenThrow(new IllegalStateException("provider down"));

        String prompt = implementationPromptFor(List.of(
                comment("7", "ai_bot", "🤖 **AI Agent**: I've been assigned to this issue."),
                comment("8", "alice", "Human clarification that must be implemented")));

        // Without the bot's id nothing can be told apart, so the issue's context stays complete.
        assertThat(prompt).contains("Human clarification that must be implemented");
        assertThat(prompt).contains("I've been assigned to this issue");
    }

    private static IssueComment comment(String authorId, String username, String body) {
        return new IssueComment(new IssueAuthor(authorId, username, null), body, null);
    }

    /** Runs a successful implementation of issue #42 with {@code issueComments} and returns the first prompt. */
    private String implementationPromptFor(List<IssueComment> issueComments) {
        WebhookPayload payload = createIssuePayload();

        when(repositoryClient.getDefaultBranch("testowner", "testrepo")).thenReturn("main");
        when(repositoryClient.getRepositoryTree("testowner", "testrepo", "main"))
                .thenReturn(List.of(new RepositoryTreeEntry("README.md", RepositoryTreeEntry.Type.FILE)));
        when(repositoryClient.getIssueComments("testowner", "testrepo", 42L)).thenReturn(issueComments);
        when(promptService.getSystemPrompt("agent")).thenReturn("You are an agent");
        when(workspaceService.prepareWorkspace(eq(repositoryPlatform), eq("testowner"), eq("testrepo"),
                eq("main"), isNull()))
                .thenReturn(WorkspaceResult.success(workspace));

        String implResponse = """
                ```json
                {
                  "summary": "Implemented the feature",
                  "runTools": [
                    {"id": "a1", "tool": "write-file", "args": ["src/Feature.java", "public class Feature {}"]},
                    {"id": "b1", "tool": "mvn", "args": ["compile", "-q", "-B"]}
                  ]
                }
                ```
                """;
        when(aiClient.chat(anyList(), anyString(), eq(List.of()), anyString(), anyInt()))
                .thenReturn(ChatTurn.text(implResponse));
        when(toolExecutionService.executeFileTool(eq(workspace), eq("write-file"), anyList()))
                .thenReturn(new ToolResult(true, 0, "File written", ""));
        when(toolExecutionService.executeTool(eq(workspace), eq("mvn"), anyList()))
                .thenReturn(new ToolResult(true, 0, "BUILD SUCCESS", ""));
        when(workspace.commitAndPush(eq("ai-agent/issue-42"),
                anyString(), eq(true)))
                .thenReturn(true);
        when(repositoryClient.createPullRequest(eq("testowner"), eq("testrepo"), anyString(), anyString(),
                eq("ai-agent/issue-42"), eq("main"))).thenReturn(1L);

        service.handleIssueAssigned(payload);

        ArgumentCaptor<String> promptCaptor = ArgumentCaptor.forClass(String.class);
        verify(aiClient, times(1)).chat(anyList(), promptCaptor.capture(), eq(List.of()), anyString(), anyInt());
        return promptCaptor.getAllValues().getFirst();
    }

    @Test
    void handleIssueAssigned_fileToolFailureWithPassingValidation_retriesInsteadOfCommittingNoChanges() {
        WebhookPayload payload = createIssuePayload();

        when(repositoryClient.getDefaultBranch("testowner", "testrepo")).thenReturn("main");
        when(repositoryClient.getRepositoryTree("testowner", "testrepo", "main"))
                .thenReturn(List.of(new RepositoryTreeEntry("README.md", RepositoryTreeEntry.Type.FILE)));
        when(promptService.getSystemPrompt("agent")).thenReturn("You are an agent");
        when(workspaceService.prepareWorkspace(eq(repositoryPlatform), eq("testowner"), eq("testrepo"),
                eq("main"), isNull()))
                .thenReturn(WorkspaceResult.success(workspace));

        String failedPatchResponse = """
                ```json
                {
                  "summary": "Try patch",
                  "runTools": [
                    {"id": "patch-1", "tool": "patch-file", "args": ["README.md", "missing", "replacement"]},
                    {"id": "validate-1", "tool": "mvn", "args": ["validate", "-q", "-B"]}
                  ]
                }
                ```
                """;
        String fixedWriteResponse = """
                ```json
                {
                  "summary": "Write file after patch failed",
                  "runTools": [
                    {"id": "write-1", "tool": "write-file", "args": ["README.md", "updated"]},
                    {"id": "validate-2", "tool": "mvn", "args": ["validate", "-q", "-B"]}
                  ]
                }
                ```
                """;
        when(aiClient.chat(anyList(), anyString(), eq(List.of()), anyString(), anyInt()))
                .thenReturn(ChatTurn.text(failedPatchResponse), ChatTurn.text(fixedWriteResponse));

        when(toolExecutionService.executeFileTool(eq(workspace), eq("patch-file"), anyList()))
                .thenReturn(new ToolResult(false, 1, "", "patch-file: search text not found in file: README.md"));
        when(toolExecutionService.executeFileTool(eq(workspace), eq("write-file"), anyList()))
                .thenReturn(new ToolResult(true, 0, "File written: README.md", ""));
        when(toolExecutionService.executeTool(eq(workspace), eq("mvn"), anyList()))
                .thenReturn(new ToolResult(true, 0, "BUILD SUCCESS", ""));

        when(workspace.commitAndPush(eq("ai-agent/issue-42"),
                anyString(), eq(true)))
                .thenReturn(true);
        when(repositoryClient.createPullRequest(eq("testowner"), eq("testrepo"), anyString(), anyString(),
                eq("ai-agent/issue-42"), eq("main"))).thenReturn(1L);

        service.handleIssueAssigned(payload);

        verify(toolExecutionService).executeFileTool(eq(workspace), eq("patch-file"),
                eq(List.of("README.md", "missing", "replacement")));
        verify(toolExecutionService).executeFileTool(eq(workspace), eq("write-file"),
                eq(List.of("README.md", "updated")));
        verify(workspace, times(1)).commitAndPush(eq("ai-agent/issue-42"),
                anyString(), eq(true));
        verify(repositoryClient).createPullRequest(eq("testowner"), eq("testrepo"), anyString(), anyString(),
                eq("ai-agent/issue-42"), eq("main"));
    }

    @Test
    void handleIssueAssigned_workspacePreparationFails_postsError() {
        WebhookPayload payload = createIssuePayload();

        when(repositoryClient.getDefaultBranch("testowner", "testrepo")).thenReturn("main");
        when(workspaceService.prepareWorkspace(eq(repositoryPlatform), any(), any(), any(), any()))
                .thenReturn(WorkspaceResult.failure("git clone failed"));

        service.handleIssueAssigned(payload);

        verify(repositoryClient, never()).createPullRequest(any(), any(), any(), any(), any(), any());
        verify(repositoryClient, atLeast(1)).postIssueComment(eq("testowner"), eq("testrepo"), eq(42L),
                contains("Failed to prepare workspace"));
    }

    @Test
    void handleIssueAssigned_unhandledFailure_postsUnifiedInternalErrorCommentAndFails() {
        WebhookPayload payload = createIssuePayload();

        when(repositoryClient.getDefaultBranch("testowner", "testrepo")).thenReturn("main");
        when(repositoryClient.getRepositoryTree("testowner", "testrepo", "main"))
                .thenReturn(List.of(new RepositoryTreeEntry("README.md", RepositoryTreeEntry.Type.FILE)));
        when(promptService.getSystemPrompt("agent")).thenReturn("You are an agent");
        when(workspaceService.prepareWorkspace(eq(repositoryPlatform), eq("testowner"), eq("testrepo"),
                eq("main"), isNull()))
                .thenReturn(WorkspaceResult.success(workspace));
        when(aiClient.chat(anyList(), anyString(), eq(List.of()), anyString(), anyInt()))
                .thenThrow(new RuntimeException("simulated coding failure"));

        // The failure is passed on, so the workflow run is recorded as failed.
        assertThatThrownBy(() -> service.handleIssueAssigned(payload))
                .hasMessage("simulated coding failure");

        verify(repositoryClient, atLeastOnce()).postIssueComment(eq("testowner"), eq("testrepo"), eq(42L),
                contains("I hit an internal error while processing this request: `simulated coding failure`"));
    }

    /**
     * Stop agent (#764): a cancelled implementation makes no AI call, pushes nothing, opens no pull
     * request, posts no error, shows "Cancelled" in its status comment and releases the issue.
     */
    @Test
    void handleIssueAssigned_cancelledByAnOperator_publishesNothingAndReleasesTheIssue() {
        WebhookPayload payload = createIssuePayload();
        when(repositoryClient.postIssueComment(eq("testowner"), eq("testrepo"), eq(42L), startsWith("## 🤖")))
                .thenReturn(CommentId.NumericCommentId.of(77L));
        when(repositoryClient.getDefaultBranch("testowner", "testrepo")).thenReturn("main");
        when(promptService.getSystemPrompt("agent")).thenReturn("You are an agent");
        when(workspaceService.prepareWorkspace(eq(repositoryPlatform), eq("testowner"), eq("testrepo"),
                eq("main"), isNull()))
                .thenReturn(WorkspaceResult.success(workspace));

        try (var run = TestAuditRuns.openCancellable(() -> true)) {
            assertThatThrownBy(() -> service.handleIssueAssigned(payload))
                    .isInstanceOf(WorkflowRunCancelledException.class);
        }

        verify(aiClient, never()).chat(anyList(), any(), anyList(), any(), any());
        verify(workspace, never()).commitAndPush(any(), any(), anyBoolean());
        verify(repositoryClient, never()).createPullRequest(any(), any(), any(), any(), any(), any());
        verify(repositoryClient, never()).postIssueComment(any(), any(), any(), contains("internal error"));
        verify(repositoryClient).updateIssueComment(eq("testowner"), eq("testrepo"), eq(42L), any(),
                contains(BotLanguages.text(null, "notice.codingAgent.status.cancelled")));
        verify(sessionService).deleteUnpublishedSession(argThat(session -> session.getId() == 1L));
        verify(sessionService, never()).setStatus(any(), eq(AgentSession.AgentSessionStatus.FAILED));
    }

    @Test
    void handleIssueAssigned_contextRequestsBranchSwitcher_usesSwitchedBaseBranch() {
        WebhookPayload payload = createIssuePayload();

        when(repositoryClient.getDefaultBranch("testowner", "testrepo")).thenReturn("main");
        when(repositoryClient.getRepositoryTree("testowner", "testrepo", "main"))
                .thenReturn(List.of(new RepositoryTreeEntry("README.md", RepositoryTreeEntry.Type.FILE)));
        when(promptService.getSystemPrompt("agent")).thenReturn("You are an agent");
        when(workspaceService.prepareWorkspace(eq(repositoryPlatform), eq("testowner"), eq("testrepo"),
                eq("main"), isNull()))
                .thenReturn(WorkspaceResult.success(workspace));

        String contextResponse = """
                ```json
                {
                  "summary": "Switch branch and inspect",
                  "requestTools": [
                    {"id": "ctx-001", "tool": "branch-switcher", "args": ["develop"]},
                    {"id": "ctx-002", "tool": "rg", "args": ["Feature", "src"]}
                  ]
                }
                ```
                """;
        String implResponse = """
                ```json
                {
                  "summary": "Implemented on develop",
                  "runTools": [
                    {"id": "f-001", "tool": "write-file", "args": ["src/Feature.java", "public class Feature {}"]},
                    {"id": "v-001", "tool": "mvn", "args": ["compile", "-q", "-B"]}
                  ]
                }
                ```
                """;
        when(aiClient.chat(anyList(), anyString(), eq(List.of()), anyString(), anyInt()))
                .thenReturn(ChatTurn.text(contextResponse), ChatTurn.text(implResponse));

        when(toolExecutionService.executeContextTool(eq(workspace), eq("branch-switcher"), eq(List.of("develop"))))
                .thenReturn(new ToolResult(true, 0, "Switched workspace branch to: develop", ""));
        when(toolExecutionService.executeContextTool(eq(workspace), eq("rg"), eq(List.of("Feature", "src"))))
                .thenReturn(new ToolResult(true, 0, "No matches found for pattern: Feature", ""));

        when(toolExecutionService.executeFileTool(eq(workspace), eq("write-file"), anyList()))
                .thenReturn(new ToolResult(true, 0, "File written: src/Feature.java", ""));
        when(toolExecutionService.executeTool(eq(workspace), eq("mvn"), anyList()))
                .thenReturn(new ToolResult(true, 0, "BUILD SUCCESS", ""));

        when(workspace.commitAndPush(eq("ai-agent/issue-42"),
                anyString(), eq(true)))
                .thenReturn(true);
        when(repositoryClient.createPullRequest(eq("testowner"), eq("testrepo"), anyString(), anyString(),
                eq("ai-agent/issue-42"), eq("develop"))).thenReturn(1L);

        service.handleIssueAssigned(payload);

        verify(toolExecutionService).executeContextTool(eq(workspace), eq("branch-switcher"), eq(List.of("develop")));
        verify(repositoryClient).createPullRequest(eq("testowner"), eq("testrepo"), anyString(), anyString(),
                eq("ai-agent/issue-42"), eq("develop"));
    }

    @Test
    void handleIssueAssigned_contextBranchSwitcherFailure_fallsBackToOriginalBaseBranch() {
        WebhookPayload payload = createIssuePayload();

        when(repositoryClient.getDefaultBranch("testowner", "testrepo")).thenReturn("main");
        when(repositoryClient.getRepositoryTree("testowner", "testrepo", "main"))
                .thenReturn(List.of(new RepositoryTreeEntry("README.md", RepositoryTreeEntry.Type.FILE)));
        when(promptService.getSystemPrompt("agent")).thenReturn("You are an agent");
        when(workspaceService.prepareWorkspace(eq(repositoryPlatform), eq("testowner"), eq("testrepo"),
                eq("main"), isNull()))
                .thenReturn(WorkspaceResult.success(workspace));

        String contextResponse = """
                ```json
                {
                  "summary": "Try branch switch",
                  "requestTools": [
                    {"id": "ctx-001", "tool": "branch-switcher", "args": ["develop"]}
                  ]
                }
                ```
                """;
        String implResponse = """
                ```json
                {
                  "summary": "Implemented on fallback branch",
                  "runTools": [
                    {"id": "f-001", "tool": "write-file", "args": ["src/Feature.java", "public class Feature {}"]},
                    {"id": "v-001", "tool": "mvn", "args": ["compile", "-q", "-B"]}
                  ]
                }
                ```
                """;
        when(aiClient.chat(anyList(), anyString(), eq(List.of()), anyString(), anyInt()))
                .thenReturn(ChatTurn.text(contextResponse), ChatTurn.text(implResponse));

        when(toolExecutionService.executeContextTool(eq(workspace), eq("branch-switcher"), eq(List.of("develop"))))
                .thenReturn(new ToolResult(false, 1, null, null));

        when(toolExecutionService.executeFileTool(eq(workspace), eq("write-file"), anyList()))
                .thenReturn(new ToolResult(true, 0, "File written: src/Feature.java", ""));
        when(toolExecutionService.executeTool(eq(workspace), eq("mvn"), anyList()))
                .thenReturn(new ToolResult(true, 0, "BUILD SUCCESS", ""));

        when(workspace.commitAndPush(eq("ai-agent/issue-42"),
                anyString(), eq(true)))
                .thenReturn(true);
        when(repositoryClient.createPullRequest(eq("testowner"), eq("testrepo"), anyString(), anyString(),
                eq("ai-agent/issue-42"), eq("main"))).thenReturn(1L);

        service.handleIssueAssigned(payload);

        verify(repositoryClient, never()).getRepositoryTree("testowner", "testrepo", "develop");
        verify(repositoryClient).createPullRequest(eq("testowner"), eq("testrepo"), anyString(), anyString(),
                eq("ai-agent/issue-42"), eq("main"));
    }

    @Test
    void handleIssueAssigned_followUpContextRequest_readsFilesFromCurrentBaseBranch() {
        WebhookPayload payload = createIssuePayload();
        payload.getIssue().setRef("refs/heads/release/1.x");

        when(repositoryClient.getRepositoryTree("testowner", "testrepo", "release/1.x"))
                .thenReturn(List.of(new RepositoryTreeEntry("pom.xml", RepositoryTreeEntry.Type.FILE)));
        when(promptService.getSystemPrompt("agent")).thenReturn("You are an agent");
        when(workspaceService.prepareWorkspace(eq(repositoryPlatform), eq("testowner"), eq("testrepo"),
                eq("release/1.x"), isNull()))
                .thenReturn(WorkspaceResult.success(workspace));

        String followUpContextResponse = """
                ```json
                {"summary": "Need pom", "requestFiles": ["pom.xml"]}
                ```
                """;
        String implResponse = """
                ```json
                {
                  "summary": "Implemented on release branch",
                  "runTools": [
                    {"id": "f-101", "tool": "write-file", "args": ["src/Feature.java", "public class Feature {}"]},
                    {"id": "v-101", "tool": "mvn", "args": ["compile", "-q", "-B"]}
                  ]
                }
                ```
                """;
        when(aiClient.chat(anyList(), anyString(), eq(List.of()), anyString(), anyInt()))
                .thenReturn(ChatTurn.text(followUpContextResponse), ChatTurn.text(implResponse));

        when(repositoryClient.getFileContent("testowner", "testrepo", "pom.xml", "release/1.x"))
                .thenReturn("<project />");

        when(toolExecutionService.executeFileTool(eq(workspace), eq("write-file"), anyList()))
                .thenReturn(new ToolResult(true, 0, "File written: src/Feature.java", ""));
        when(toolExecutionService.executeTool(eq(workspace), eq("mvn"), anyList()))
                .thenReturn(new ToolResult(true, 0, "BUILD SUCCESS", ""));

        when(workspace.commitAndPush(eq("ai-agent/issue-42"),
                anyString(), eq(true)))
                .thenReturn(true);
        when(repositoryClient.createPullRequest(eq("testowner"), eq("testrepo"), anyString(), anyString(),
                eq("ai-agent/issue-42"), eq("release/1.x"))).thenReturn(1L);

        service.handleIssueAssigned(payload);

        verify(repositoryClient).getFileContent("testowner", "testrepo", "pom.xml", "release/1.x");
        verify(repositoryClient, never()).getFileContent("testowner", "testrepo", "pom.xml", "main");
        verify(repositoryClient).createPullRequest(eq("testowner"), eq("testrepo"), anyString(), anyString(),
                eq("ai-agent/issue-42"), eq("release/1.x"));
    }

    @Test
    void handleIssueAssigned_aiReturnsNoTools_postsFailure() {
        WebhookPayload payload = createIssuePayload();

        when(repositoryClient.getDefaultBranch("testowner", "testrepo")).thenReturn("main");
        when(repositoryClient.getRepositoryTree("testowner", "testrepo", "main")).thenReturn(List.of());
        when(promptService.getSystemPrompt("agent")).thenReturn("You are an agent");
        when(workspaceService.prepareWorkspace(eq(repositoryPlatform), any(), any(), any(), any()))
                .thenReturn(WorkspaceResult.success(workspace));
        // AI never provides runTools
        when(aiClient.chat(anyList(), anyString(), eq(List.of()), anyString(), anyInt()))
                .thenReturn(ChatTurn.text("I don't know how to do this"));

        service.handleIssueAssigned(payload);

        verify(repositoryClient, never()).createPullRequest(any(), any(), any(), any(), any(), any());
        verify(workspace, never()).commitAndPush(any(), any(), anyBoolean());
    }

    @Test
    void handleIssueAssigned_commitAndPushFails_postsError() {
        WebhookPayload payload = createIssuePayload();

        when(repositoryClient.getDefaultBranch("testowner", "testrepo")).thenReturn("main");
        when(repositoryClient.getRepositoryTree("testowner", "testrepo", "main")).thenReturn(List.of());
        when(promptService.getSystemPrompt("agent")).thenReturn("You are an agent");
        when(workspaceService.prepareWorkspace(eq(repositoryPlatform), any(), any(), any(), any()))
                .thenReturn(WorkspaceResult.success(workspace));

        String implResponse = """
                ```json
                {
                  "summary": "Implemented",
                  "runTools": [
                    {"id": "a1b2-0001", "tool": "write-file", "args": ["src/F.java", "class F {}"]},
                    {"id": "a1b2-0002", "tool": "mvn", "args": ["compile"]}
                  ]
                }
                ```
                """;
        when(aiClient.chat(anyList(), anyString(), eq(List.of()), anyString(), anyInt()))
                .thenReturn(ChatTurn.text(implResponse));

        when(toolExecutionService.executeFileTool(any(), any(), any()))
                .thenReturn(new ToolResult(true, 0, "ok", ""));
        when(toolExecutionService.executeTool(any(), any(), any()))
                .thenReturn(new ToolResult(true, 0, "BUILD SUCCESS", ""));
        // Commit fails
        when(workspace.commitAndPush(any(), any(), anyBoolean()))
                .thenReturn(false);

        service.handleIssueAssigned(payload);

        // No PR created
        verify(repositoryClient, never()).createPullRequest(any(), any(), any(), any(), any(), any());
        // Error comment posted
        verify(repositoryClient, atLeast(1)).postIssueComment(eq("testowner"), eq("testrepo"), eq(42L),
                contains("pushing the branch failed"));
    }

    @Test
    void handleIssueAssigned_mcpFailureWithSuccessfulValidation_stillCompletes() {
        WebhookPayload payload = createIssuePayload();
        IssueImplementationService serviceWithMcp = createServiceWithMcp();

        when(repositoryClient.getDefaultBranch("testowner", "testrepo")).thenReturn("main");
        when(repositoryClient.getRepositoryTree("testowner", "testrepo", "main"))
                .thenReturn(List.of(new RepositoryTreeEntry("README.md", RepositoryTreeEntry.Type.FILE)));
        when(promptService.getSystemPrompt("agent")).thenReturn("You are an agent");
        when(workspaceService.prepareWorkspace(eq(repositoryPlatform), eq("testowner"), eq("testrepo"),
                eq("main"), isNull()))
                .thenReturn(WorkspaceResult.success(workspace));

        String implResponse = """
                ```json
                {
                  "summary": "Implement with MCP lookup",
                  "runTools": [
                    {"id": "mcp-1", "tool": "mcp:github:list_issues", "args": [{"owner":"tmseidel","repo":"ai-git-bot"}]},
                    {"id": "file-1", "tool": "write-file", "args": ["src/Feature.java", "public class Feature {}"]},
                    {"id": "val-1", "tool": "mvn", "args": ["compile", "-q", "-B"]}
                  ]
                }
                ```
                """;
        when(aiClient.chat(anyList(), anyString(), eq(List.of()), anyString(), anyInt()))
                .thenReturn(ChatTurn.text(implResponse));

        when(mcpOrchestrationService.isMcpTool(any(McpToolCatalog.class), eq("mcp:github:list_issues"))).thenReturn(true);
        when(mcpOrchestrationService.executeTool(any(), any(), eq("mcp:github:list_issues"), anyList()))
                .thenReturn(new ToolResult(false, 1, "", "cursor pagination required"));

        when(toolExecutionService.executeFileTool(eq(workspace), eq("write-file"), anyList()))
                .thenReturn(new ToolResult(true, 0, "File written", ""));
        when(toolExecutionService.executeTool(eq(workspace), eq("mvn"), anyList()))
                .thenReturn(new ToolResult(true, 0, "BUILD SUCCESS", ""));

        when(workspace.commitAndPush(eq("ai-agent/issue-42"),
                anyString(), eq(true)))
                .thenReturn(true);
        when(repositoryClient.createPullRequest(eq("testowner"), eq("testrepo"), anyString(), anyString(),
                eq("ai-agent/issue-42"), eq("main"))).thenReturn(1L);

        serviceWithMcp.handleIssueAssigned(payload);

        verify(workspace).commitAndPush(eq("ai-agent/issue-42"),
                anyString(), eq(true));
        verify(repositoryClient).createPullRequest(eq("testowner"), eq("testrepo"), anyString(), anyString(),
                eq("ai-agent/issue-42"), eq("main"));
    }

    // ---- handleIssueComment tests ----

    @Test
    void handleIssueComment_requestsContextToolsThenImplements() {
        WebhookPayload payload = createCommentPayload("Please trace where Config is used");

        AgentSession session = new AgentSession("testowner", "testrepo", 42L, "Add new feature X");
        session.setBranchName("ai-agent/issue-42");
        session.setPrNumber(1L);
        session.setStatus(AgentSession.AgentSessionStatus.PR_CREATED);

        when(sessionService.getSessionByIssue("testowner", "testrepo", 42L))
                .thenReturn(Optional.of(session));
        // compactContextWindow now reloads + returns the managed entity; the
        // handler rebinds to it, so return the same session to preserve state.
        when(sessionService.compactContextWindow(any())).thenReturn(session);
        when(repositoryClient.getIssueComments("testowner", "testrepo", 42L))
                .thenReturn(List.of(comment(null, "alice", "Existing clarification from issue author")));
        when(repositoryClient.getDefaultBranch("testowner", "testrepo")).thenReturn("main");
        when(promptService.getSystemPrompt("agent")).thenReturn("You are an agent");
        when(sessionService.toAiMessages(any())).thenReturn(
                new ArrayList<>(List.of(AiMessage.builder().role("user").content("Please trace where Config is used").build())));
        when(workspaceService.prepareWorkspace(eq(repositoryPlatform), eq("testowner"), eq("testrepo"),
                eq("ai-agent/issue-42"), isNull()))
                .thenReturn(WorkspaceResult.success(workspace));

        // First: request context tools
        String firstResponse = """
                ```json
                {
                  "summary": "Need to search for usages",
                  "requestTools": [
                    {"id": "ctx-001", "tool": "rg", "args": ["ConfigService", "src"]}
                  ]
                }
                ```
                """;
        // Second: implementation with patch-file + mvn
        String secondResponse = """
                ```json
                {
                  "summary": "Updated config after tracing usages",
                  "runTools": [
                    {"id": "f-001", "tool": "patch-file", "args": ["src/Config.java", "old", "new"]},
                    {"id": "v-001", "tool": "mvn", "args": ["compile"]}
                  ]
                }
                ```
                """;
        when(aiClient.chat(anyList(), anyString(), eq(List.of()), anyString(), anyInt()))
                .thenReturn(ChatTurn.text(firstResponse), ChatTurn.text(secondResponse));

        // Context tool stub (executeContextTool is called directly, no isContextTool check needed)
        when(toolExecutionService.executeContextTool(eq(workspace), eq("rg"), anyList()))
                .thenReturn(new ToolResult(true, 0, "src/Config.java:12: ConfigService configService", ""));

        // File tool stubs for second round
        when(toolExecutionService.executeFileTool(eq(workspace), eq("patch-file"), anyList()))
                .thenReturn(new ToolResult(true, 0, "File patched", ""));
        when(toolExecutionService.executeTool(eq(workspace), eq("mvn"), anyList()))
                .thenReturn(new ToolResult(true, 0, "BUILD SUCCESS", ""));
        when(workspace.commitAndPush(eq("ai-agent/issue-42"),
                anyString(), eq(false)))
                .thenReturn(true);

        service.handleIssueComment(payload);

        verify(toolExecutionService).executeContextTool(eq(workspace), eq("rg"),
                eq(List.of("ConfigService", "src")));
        verify(toolExecutionService).executeFileTool(eq(workspace), eq("patch-file"),
                eq(List.of("src/Config.java", "old", "new")));
        verify(workspace).commitAndPush(eq("ai-agent/issue-42"),
                anyString(), eq(false));
        verify(workspace).close();
        ArgumentCaptor<String> promptCaptor = ArgumentCaptor.forClass(String.class);
        verify(aiClient, times(2)).chat(anyList(), promptCaptor.capture(), eq(List.of()), anyString(), anyInt());
        assertThat(promptCaptor.getAllValues().getFirst()).contains("Existing clarification from issue author");
        assertThat(promptCaptor.getAllValues().getFirst()).contains("Please trace where Config is used");
    }

    @Test
    void handleIssueComment_followUpContextRequest_readsFilesFromWorkingBranch() {
        WebhookPayload payload = createCommentPayload("Please inspect the current branch state");

        AgentSession session = new AgentSession("testowner", "testrepo", 42L, "Add new feature X");
        session.setBranchName("ai-agent/issue-42");
        session.setPrNumber(1L);
        session.setStatus(AgentSession.AgentSessionStatus.PR_CREATED);

        when(sessionService.getSessionByIssue("testowner", "testrepo", 42L))
                .thenReturn(Optional.of(session));
        // compactContextWindow now reloads + returns the managed entity; the
        // handler rebinds to it, so return the same session to preserve state.
        when(sessionService.compactContextWindow(any())).thenReturn(session);
        when(repositoryClient.getDefaultBranch("testowner", "testrepo")).thenReturn("main");
        when(promptService.getSystemPrompt("agent")).thenReturn("You are an agent");
        when(sessionService.toAiMessages(any())).thenReturn(
                new ArrayList<>(List.of(AiMessage.builder().role("user").content("Please inspect the current branch state").build())));
        when(workspaceService.prepareWorkspace(eq(repositoryPlatform), eq("testowner"), eq("testrepo"),
                eq("ai-agent/issue-42"), isNull()))
                .thenReturn(WorkspaceResult.success(workspace));

        String firstResponse = """
                ```json
                {
                  "summary": "Need file contents from the working branch",
                  "requestFiles": ["README.md"]
                }
                ```
                """;
        String secondResponse = """
                ```json
                {
                  "summary": "Updated docs after reviewing working branch",
                  "runTools": [
                    {"id": "f-201", "tool": "patch-file", "args": ["README.md", "old", "new"]},
                    {"id": "v-201", "tool": "mvn", "args": ["compile"]}
                  ]
                }
                ```
                """;
        when(aiClient.chat(anyList(), anyString(), eq(List.of()), anyString(), anyInt()))
                .thenReturn(ChatTurn.text(firstResponse), ChatTurn.text(secondResponse));

        when(repositoryClient.getFileContent("testowner", "testrepo", "README.md", "ai-agent/issue-42"))
                .thenReturn("branch-specific readme");

        when(toolExecutionService.executeFileTool(eq(workspace), eq("patch-file"), anyList()))
                .thenReturn(new ToolResult(true, 0, "File patched", ""));
        when(toolExecutionService.executeTool(eq(workspace), eq("mvn"), anyList()))
                .thenReturn(new ToolResult(true, 0, "BUILD SUCCESS", ""));
        when(workspace.commitAndPush(eq("ai-agent/issue-42"),
                anyString(), eq(false)))
                .thenReturn(true);

        service.handleIssueComment(payload);

        verify(repositoryClient).getFileContent("testowner", "testrepo", "README.md", "ai-agent/issue-42");
        verify(repositoryClient, never()).getFileContent("testowner", "testrepo", "README.md", "main");
    }

    @Test
    void handleIssueComment_unhandledFailure_postsUnifiedInternalErrorCommentAndFails() {
        WebhookPayload payload = createCommentPayload("Please continue");

        AgentSession session = new AgentSession("testowner", "testrepo", 42L, "Add new feature X");
        session.setBranchName("ai-agent/issue-42");
        session.setPrNumber(1L);
        session.setStatus(AgentSession.AgentSessionStatus.PR_CREATED);

        when(sessionService.getSessionByIssue("testowner", "testrepo", 42L))
                .thenReturn(Optional.of(session));
        // compactContextWindow now reloads + returns the managed entity; the
        // handler rebinds to it, so return the same session to preserve state.
        when(sessionService.compactContextWindow(any())).thenReturn(session);
        when(repositoryClient.getDefaultBranch("testowner", "testrepo")).thenReturn("main");
        when(promptService.getSystemPrompt("agent")).thenReturn("You are an agent");
        when(workspaceService.prepareWorkspace(eq(repositoryPlatform), eq("testowner"), eq("testrepo"),
                eq("ai-agent/issue-42"), isNull()))
                .thenReturn(WorkspaceResult.success(workspace));
        when(aiClient.chat(anyList(), anyString(), eq(List.of()), anyString(), anyInt()))
                .thenThrow(new RuntimeException("follow-up coding failure"));

        // The failure is passed on, so the workflow run is recorded as failed.
        assertThatThrownBy(() -> service.handleIssueComment(payload))
                .hasMessage("follow-up coding failure");

        verify(repositoryClient).postIssueComment(eq("testowner"), eq("testrepo"), eq(42L),
                contains("I hit an internal error while processing this request: `follow-up coding failure`"));
    }

    @Test
    void handleIssueComment_mcpFailureWithSuccessfulValidation_stillCompletes() {
        WebhookPayload payload = createCommentPayload("Please continue");
        IssueImplementationService serviceWithMcp = createServiceWithMcp();

        AgentSession session = new AgentSession("testowner", "testrepo", 42L, "Add new feature X");
        session.setBranchName("ai-agent/issue-42");
        session.setPrNumber(1L);
        session.setStatus(AgentSession.AgentSessionStatus.PR_CREATED);

        when(sessionService.getSessionByIssue("testowner", "testrepo", 42L))
                .thenReturn(Optional.of(session));
        // compactContextWindow now reloads + returns the managed entity; the
        // handler rebinds to it, so return the same session to preserve state.
        when(sessionService.compactContextWindow(any())).thenReturn(session);
        when(repositoryClient.getDefaultBranch("testowner", "testrepo")).thenReturn("main");
        when(promptService.getSystemPrompt("agent")).thenReturn("You are an agent");
        when(sessionService.toAiMessages(any())).thenReturn(
                new ArrayList<>(List.of(AiMessage.builder().role("user").content("Please continue").build())));
        when(workspaceService.prepareWorkspace(eq(repositoryPlatform), eq("testowner"), eq("testrepo"),
                eq("ai-agent/issue-42"), isNull()))
                .thenReturn(WorkspaceResult.success(workspace));

        String response = """
                ```json
                {
                  "summary": "Follow-up",
                  "runTools": [
                    {"id": "mcp-1", "tool": "mcp:github:list_issues", "args": [{"owner":"tmseidel","repo":"ai-git-bot"}]},
                    {"id": "file-1", "tool": "patch-file", "args": ["README.md", "old", "new"]},
                    {"id": "val-1", "tool": "mvn", "args": ["compile"]}
                  ]
                }
                ```
                """;
        when(aiClient.chat(anyList(), anyString(), eq(List.of()), anyString(), anyInt())).thenReturn(ChatTurn.text(response));

        when(mcpOrchestrationService.isMcpTool(any(McpToolCatalog.class), eq("mcp:github:list_issues"))).thenReturn(true);
        when(mcpOrchestrationService.executeTool(any(), any(), eq("mcp:github:list_issues"), anyList()))
                .thenReturn(new ToolResult(false, 1, "", "cursor pagination required"));

        when(toolExecutionService.executeFileTool(eq(workspace), eq("patch-file"), anyList()))
                .thenReturn(new ToolResult(true, 0, "File patched", ""));
        when(toolExecutionService.executeTool(eq(workspace), eq("mvn"), anyList()))
                .thenReturn(new ToolResult(true, 0, "BUILD SUCCESS", ""));
        when(workspace.commitAndPush(eq("ai-agent/issue-42"),
                anyString(), eq(false)))
                .thenReturn(true);

        serviceWithMcp.handleIssueComment(payload);

        verify(workspace).commitAndPush(eq("ai-agent/issue-42"),
                anyString(), eq(false));
    }

    // ---- response language (#689) ----

    @Test
    void handleIssueAssigned_inBotLanguage_postsTheStatusCommentsInThatLanguage() {
        WebhookPayload payload = createIssuePayload();
        when(repositoryClient.getDefaultBranch("testowner", "testrepo")).thenReturn("main");
        when(workspaceService.prepareWorkspace(eq(repositoryPlatform), any(), any(), any(), any()))
                .thenReturn(WorkspaceResult.failure("git clone failed"));

        serviceInLanguage("pl").handleIssueAssigned(payload);

        verify(repositoryClient).postIssueComment(eq("testowner"), eq("testrepo"), eq(42L),
                startsWith("## 🤖 " + BotLanguages.text("pl", "notice.codingAgent.status.title", "AI Agent")));
        verify(repositoryClient).postIssueComment(eq("testowner"), eq("testrepo"), eq(42L),
                contains("🚀 " + BotLanguages.text("pl", "notice.codingAgent.assigned")));
        verify(repositoryClient).postIssueComment("testowner", "testrepo", 42L,
                "⚠️ **AI Agent**: " + BotLanguages.text("pl", "notice.codingAgent.workspaceFailed", "git clone failed"));
        verify(repositoryClient, never()).postIssueComment(any(), any(), any(), contains("Failed to prepare workspace"));
    }

    @Test
    void handleIssueAssigned_inBotLanguage_postsTheAnswerCommentInThatLanguage() {
        WebhookPayload payload = createIssuePayload();
        when(repositoryClient.getDefaultBranch("testowner", "testrepo")).thenReturn("main");
        when(repositoryClient.getRepositoryTree("testowner", "testrepo", "main")).thenReturn(List.of());
        when(promptService.getSystemPrompt("agent")).thenReturn("You are an agent");
        when(workspaceService.prepareWorkspace(eq(repositoryPlatform), any(), any(), any(), any()))
                .thenReturn(WorkspaceResult.success(workspace));
        when(workspace.hasUncommittedChanges()).thenReturn(false);
        when(aiClient.supportsNativeTools()).thenReturn(true);
        String answer = "docker-compose.yaml starts with version, services, then the ollama service.";
        doReturn(new ChatTurn(answer, List.of(), StopReason.END_TURN, 100L, 20L))
                .when(aiClient).chat(anyList(), anyString(), anyList(), anyString(), anyInt());

        serviceInLanguage("pl").handleIssueAssigned(payload);

        verify(repositoryClient).postIssueComment("testowner", "testrepo", 42L,
                "🤖 **AI Agent**: " + BotLanguages.text("pl", "notice.codingAgent.answerIntro") + "\n\n"
                        + answer + "\n\n---\n*" + BotLanguages.text("pl", "notice.codingAgent.answerNoPr") + "*");
    }

    @Test
    void handleIssueAssigned_pullRequestBodyKeepsTheClosingKeywordAndTranslatesTheRest() {
        WebhookPayload payload = createIssuePayload();
        stubLegacyRunThatOpensAPullRequest();

        serviceInLanguage("pl").handleIssueAssigned(payload);

        ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
        verify(repositoryClient).createPullRequest(eq("testowner"), eq("testrepo"), anyString(), body.capture(),
                eq("ai-agent/issue-42"), eq("main"));
        assertThat(body.getValue())
                .startsWith("Fixes #42")
                .contains("## " + BotLanguages.text("pl", "notice.codingAgent.summary") + "\n\nImplemented the feature")
                .endsWith("---\n*" + BotLanguages.text("pl", "notice.codingAgent.prFooter") + "*\n")
                .doesNotContain("## Summary")
                .doesNotContain("automatically generated");
        // The run's first user message repeats the language instruction: the agent's notes
        // between tool calls are posted and otherwise follow the English task text.
        ArgumentCaptor<String> kickoff = ArgumentCaptor.forClass(String.class);
        verify(aiClient).chat(anyList(), kickoff.capture(), eq(List.of()), anyString(), anyInt());
        assertThat(kickoff.getValue()).endsWith("\n\n" + BotLanguages.promptInstruction("pl"));
    }

    @Test
    void handleIssueAssigned_withoutLanguage_pullRequestBodyAndKickoffStayEnglish() {
        WebhookPayload payload = createIssuePayload();
        stubLegacyRunThatOpensAPullRequest();

        service.handleIssueAssigned(payload);

        ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
        verify(repositoryClient).createPullRequest(eq("testowner"), eq("testrepo"), anyString(), body.capture(),
                eq("ai-agent/issue-42"), eq("main"));
        assertThat(body.getValue()).isEqualTo(String.format("Fixes #42%n%n") + "## Summary\n\nImplemented the feature\n\n"
                + "\n---\n*This PR was automatically generated by the AI implementation agent. "
                + "Please review carefully before merging.*\n");
        ArgumentCaptor<String> kickoff = ArgumentCaptor.forClass(String.class);
        verify(aiClient).chat(anyList(), kickoff.capture(), eq(List.of()), anyString(), anyInt());
        assertThat(kickoff.getValue()).doesNotContain("Response language");
    }

    /** A legacy-mode run that writes a file, passes the build and opens a pull request. */
    private void stubLegacyRunThatOpensAPullRequest() {
        stubPreparedWorkspace();
        when(aiClient.chat(anyList(), anyString(), eq(List.of()), anyString(), anyInt()))
                .thenReturn(ChatTurn.text("""
                        ```json
                        {
                          "summary": "Implemented the feature",
                          "runTools": [
                            {"id": "w1", "tool": "write-file", "args": ["src/Feature.java", "public class Feature {}"]},
                            {"id": "m1", "tool": "mvn", "args": ["compile", "-q", "-B"]}
                          ]
                        }
                        ```
                        """));
        when(toolExecutionService.executeFileTool(eq(workspace), eq("write-file"), anyList()))
                .thenReturn(new ToolResult(true, 0, "File written: src/Feature.java", ""));
        when(toolExecutionService.executeTool(eq(workspace), eq("mvn"), anyList()))
                .thenReturn(new ToolResult(true, 0, "BUILD SUCCESS", ""));
        when(workspace.commitAndPush(eq("ai-agent/issue-42"), anyString(), eq(true))).thenReturn(true);
        when(repositoryClient.createPullRequest(eq("testowner"), eq("testrepo"), anyString(), anyString(),
                eq("ai-agent/issue-42"), eq("main"))).thenReturn(1L);
    }

    private IssueImplementationService serviceInLanguage(String language) {
        AgentConfigProperties agentConfig = new AgentConfigProperties();
        agentConfig.setEnabled(true);
        agentConfig.setMaxFiles(10);
        agentConfig.setBranchPrefix("ai-agent/");
        IssueImplementationContext context = new IssueImplementationContext(
                repositoryPlatform, aiClient, null, null, null, McpToolCatalog.empty(), null, 200_000, language);
        return new IssueImplementationService(context, collaborators(agentConfig));
    }

    // ---- completion after a passing validation (#779) ----

    @Test
    void handleIssueAssigned_validationAfterEachStep_opensThePullRequestAfterTheLastStep() {
        stubNativeRunWithPassingBuild();
        doReturn(writeAndValidateTurn("one"), writeAndValidateTurn("two"), writeAndValidateTurn("three"),
                new ChatTurn("All three steps are done.", List.of(), StopReason.END_TURN, 100L, 20L))
                .when(aiClient).chat(anyList(), anyString(), anyList(), anyString(), anyInt());

        service.handleIssueAssigned(createIssuePayload());

        verify(toolExecutionService, times(3)).executeFileTool(eq(workspace), eq("write-file"), anyList());
        verify(aiClient, times(4)).chat(anyList(), anyString(), anyList(), anyString(), anyInt());
        verify(repositoryClient).createPullRequest(eq("testowner"), eq("testrepo"), contains("(fixes #42)"),
                startsWith("Fixes #42"), eq("ai-agent/issue-42"), eq("main"));
        verify(workspace).commitAndPush(eq("ai-agent/issue-42"), startsWith("agent: implement #42"), eq(true));
    }

    @Test
    void handleIssueAssigned_budgetExhaustedAfterAPassingBuild_opensAPullRequestThatDoesNotCloseTheIssue() {
        stubNativeRunWithPassingBuild();
        // Never stops calling tools, so the run ends at its tool-round cap.
        doReturn(writeAndValidateTurn("again"))
                .when(aiClient).chat(anyList(), anyString(), anyList(), anyString(), anyInt());

        service.handleIssueAssigned(createIssuePayload());

        String note = BotLanguages.text(null, "notice.codingAgent.unconfirmedNote");
        ArgumentCaptor<String> title = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> commit = ArgumentCaptor.forClass(String.class);
        verify(repositoryClient).createPullRequest(eq("testowner"), eq("testrepo"), title.capture(),
                body.capture(), eq("ai-agent/issue-42"), eq("main"));
        verify(workspace).commitAndPush(eq("ai-agent/issue-42"), commit.capture(), eq(true));
        assertThat(body.getValue()).startsWith("Refs #42").contains(note);
        assertThat(title.getValue()).endsWith("(refs #42)");
        // Every platform's closing keywords, GitLab's "implement" included.
        assertThat(List.of(title.getValue(), body.getValue(), commit.getValue())).allSatisfy(text ->
                assertThat(text).doesNotContainPattern("(?i)(fix|clos|resolv|implement)\\w*:? +#42"));
        assertThat(postedComments()).anySatisfy(comment -> assertThat(comment).contains(note))
                .noneSatisfy(comment -> assertThat(comment).contains("Implementation complete"));
    }

    @Test
    void resolveMergeConflicts_budgetExhaustedAfterAPassingBuild_isNotASuccess() {
        when(promptService.getSystemPrompt("agent")).thenReturn("You are an agent");
        stubNativePassingTools();
        doReturn(writeAndValidateTurn("again"))
                .when(aiClient).chat(anyList(), anyString(), anyList(), anyString(), anyInt());

        assertThat(service.resolveMergeConflicts(workspace, "testowner", "testrepo", 7L, "Add feature",
                "feature", "Resolve the merge conflicts.").success()).isFalse();
    }

    @Test
    void handleIssueComment_budgetExhaustedAfterAPassingBuild_pushesToTheExistingPrWithAWarning() {
        AgentSession session = new AgentSession("testowner", "testrepo", 42L, "Add new feature X");
        session.setPrNumber(1L);
        session.setStatus(AgentSession.AgentSessionStatus.PR_CREATED);
        when(sessionService.getSessionByIssue("testowner", "testrepo", 42L)).thenReturn(Optional.of(session));
        when(sessionService.compactContextWindow(any())).thenReturn(session);
        when(sessionService.toAiMessages(any())).thenReturn(new ArrayList<>());
        when(repositoryClient.getDefaultBranch("testowner", "testrepo")).thenReturn("main");
        when(promptService.getSystemPrompt("agent")).thenReturn("You are an agent");
        when(workspaceService.prepareWorkspace(eq(repositoryPlatform), any(), any(), any(), any()))
                .thenReturn(WorkspaceResult.success(workspace));
        when(workspace.commitAndPush(any(), any(), anyBoolean())).thenReturn(true);
        stubNativePassingTools();
        // Never stops calling tools, so the run ends at its tool-round cap.
        doReturn(writeAndValidateTurn("again"))
                .when(aiClient).chat(anyList(), anyString(), anyList(), anyString(), anyInt());

        service.handleIssueComment(createCommentPayload("Please continue", 42L));

        verify(workspace).commitAndPush(eq("ai-agent/issue-42"), contains("follow-up for #42"), eq(true));
        verify(repositoryClient, never()).createPullRequest(any(), any(), any(), any(), any(), any());
        assertThat(postedComments()).anySatisfy(comment -> assertThat(comment)
                .contains("additional changes")
                .contains(BotLanguages.text(null, "notice.codingAgent.unconfirmedNote")));
    }

    private void stubNativeRunWithPassingBuild() {
        stubPreparedWorkspace();
        when(workspace.commitAndPush(any(), any(), anyBoolean())).thenReturn(true);
        when(repositoryClient.createPullRequest(any(), any(), any(), any(), any(), any())).thenReturn(1L);
        stubNativePassingTools();
    }

    private void stubNativePassingTools() {
        when(aiClient.supportsNativeTools()).thenReturn(true);
        when(workspace.contentFingerprint()).thenReturn(Optional.of("tree"));
        when(toolExecutionService.executeFileTool(eq(workspace), eq("write-file"), anyList()))
                .thenReturn(new ToolResult(true, 0, "File written", ""));
        when(toolExecutionService.executeTool(eq(workspace), eq("mvn"), anyList()))
                .thenReturn(new ToolResult(true, 0, "BUILD SUCCESS", ""));
    }

    private static ChatTurn writeAndValidateTurn(String step) {
        var write = JsonNodeFactory.instance.objectNode();
        write.put("path", step + ".txt");
        write.put("content", step);
        var validate = JsonNodeFactory.instance.objectNode();
        validate.set("args", JsonNodeFactory.instance.arrayNode().add("test"));
        return new ChatTurn("", List.of(new ToolCall("w-" + step, "write-file", write),
                new ToolCall("v-" + step, "mvn", validate)), StopReason.TOOL_USE, 100L, 10L);
    }

    // ---- answer-only completion (issue #418) ----

    @Test
    void handleIssueAssigned_nativeAnswerWithoutChanges_postsAnswerAndOpensNoPr() {
        WebhookPayload payload = createIssuePayload();

        when(repositoryClient.getDefaultBranch("testowner", "testrepo")).thenReturn("main");
        when(repositoryClient.getRepositoryTree("testowner", "testrepo", "main")).thenReturn(List.of());
        when(promptService.getSystemPrompt("agent")).thenReturn("You are an agent");
        when(workspaceService.prepareWorkspace(eq(repositoryPlatform), any(), any(), any(), any()))
                .thenReturn(WorkspaceResult.success(workspace));
        when(workspace.hasUncommittedChanges()).thenReturn(false);
        // NATIVE mode: the model never calls a tool and answers in prose.
        when(aiClient.supportsNativeTools()).thenReturn(true);
        String answer = "docker-compose.yaml starts with version, services, then the ollama service.";
        doReturn(new ChatTurn(answer, List.of(), StopReason.END_TURN, 100L, 20L))
                .when(aiClient).chat(anyList(), anyString(), anyList(), anyString(), anyInt());

        service.handleIssueAssigned(payload);

        ArgumentCaptor<String> comments = ArgumentCaptor.forClass(String.class);
        verify(repositoryClient, atLeastOnce()).postIssueComment(eq("testowner"), eq("testrepo"),
                any(), comments.capture());
        assertThat(comments.getAllValues()).anySatisfy(comment -> {
            assertThat(comment).contains(answer);
            assertThat(comment).contains("No pull request was opened");
            // The wording reports what the agent did, never that the issue needs no
            // change: a weak model can give up after the nudge and still be published.
            assertThat(comment).contains("I did not make any code changes");
            assertThat(comment.toLowerCase()).doesNotContain("no code changes are needed");
        });
        verify(sessionService).setStatus(any(), eq(AgentSession.AgentSessionStatus.ANSWERED));
        verify(workspace, never()).commitAndPush(any(), any(), anyBoolean());
        verify(repositoryClient, never()).createPullRequest(any(), any(), any(), any(), any(), any());
    }

    @Test
    void handleIssueComment_nativeAnswerOnIssueWithPr_keepsPrStatusAndPostsAnswer() {
        WebhookPayload payload = createCommentPayload("What does the docker-compose file declare?");

        AgentSession session = new AgentSession("testowner", "testrepo", 42L, "Add new feature X");
        session.setBranchName("ai-agent/issue-42");
        session.setPrNumber(1L);
        session.setStatus(AgentSession.AgentSessionStatus.PR_CREATED);

        when(sessionService.getSessionByIssue("testowner", "testrepo", 42L)).thenReturn(Optional.of(session));
        when(sessionService.compactContextWindow(any())).thenReturn(session);
        when(repositoryClient.getDefaultBranch("testowner", "testrepo")).thenReturn("main");
        when(promptService.getSystemPrompt("agent")).thenReturn("You are an agent");
        when(sessionService.toAiMessages(any())).thenReturn(new ArrayList<>());
        when(workspaceService.prepareWorkspace(eq(repositoryPlatform), eq("testowner"), eq("testrepo"),
                eq("ai-agent/issue-42"), isNull())).thenReturn(WorkspaceResult.success(workspace));
        when(workspace.hasUncommittedChanges()).thenReturn(false);
        when(aiClient.supportsNativeTools()).thenReturn(true);
        String answer = "The compose file declares ollama, gitea and postgres.";
        doReturn(new ChatTurn(answer, List.of(), StopReason.END_TURN, 100L, 20L))
                .when(aiClient).chat(anyList(), anyString(), anyList(), anyString(), anyInt());

        service.handleIssueComment(payload);

        ArgumentCaptor<String> comments = ArgumentCaptor.forClass(String.class);
        verify(repositoryClient, atLeastOnce()).postIssueComment(eq("testowner"), eq("testrepo"),
                any(), comments.capture());
        assertThat(comments.getAllValues()).anySatisfy(comment -> {
            assertThat(comment).contains(answer);
            assertThat(comment).contains("No pull request was opened");
            assertThat(comment).contains("I did not make any code changes");
        });
        // An answer to a follow-up question must not erase the open-PR state.
        verify(sessionService).setStatus(eq(session), eq(AgentSession.AgentSessionStatus.PR_CREATED));
        verify(workspace, never()).commitAndPush(any(), any(), anyBoolean());
    }

    /**
     * A comment on a pull request carries the PR number, while the session that answers it belongs
     * to the issue the PR implements — two different numbers. The branch name, the commit message
     * and the PR body must name the issue; only the replies belong to the thread the user wrote in.
     */
    @Test
    void handleIssueComment_onPullRequest_namesTheSessionIssueButRepliesOnTheThread() {
        WebhookPayload payload = createCommentPayload("Please finish the implementation", 261L);
        // The webhook dispatcher marks the issue of a pull request comment as a pull request.
        payload.getIssue().setPullRequest(new WebhookPayload.IssuePullRequest());
        CommentId statusId = CommentId.NumericCommentId.of(5L);
        when(repositoryClient.postPullRequestComment(eq("testowner"), eq("testrepo"), eq(261L), anyString()))
                .thenReturn(statusId);

        AgentSession session = new AgentSession("testowner", "testrepo", 260L, "Add new feature X");
        // No branch yet, so this run has to create one; the pull request already exists, so it
        // must not open a second one.
        session.setPrNumber(261L);
        session.setStatus(AgentSession.AgentSessionStatus.PR_CREATED);

        // The comment sits on the PR, so the issue lookup misses and the PR fallback finds it.
        when(sessionService.getSessionByIssue("testowner", "testrepo", 261L)).thenReturn(Optional.empty());
        when(sessionService.getSessionByPr("testowner", "testrepo", 261L)).thenReturn(Optional.of(session));
        when(sessionService.compactContextWindow(any())).thenReturn(session);
        when(repositoryClient.getDefaultBranch("testowner", "testrepo")).thenReturn("main");
        when(promptService.getSystemPrompt("agent")).thenReturn("You are an agent");
        when(sessionService.toAiMessages(any())).thenReturn(new ArrayList<>(List.of(
                AiMessage.builder().role("user").content("Please finish the implementation").build())));
        when(workspaceService.prepareWorkspace(eq(repositoryPlatform), eq("testowner"), eq("testrepo"),
                eq("main"), isNull())).thenReturn(WorkspaceResult.success(workspace));

        String implResponse = """
                ```json
                {
                  "summary": "Implemented",
                  "runTools": [
                    {"id": "pr-001", "tool": "patch-file", "args": ["src/F.java", "old", "new"]},
                    {"id": "pr-002", "tool": "mvn", "args": ["compile"]}
                  ]
                }
                ```
                """;
        when(aiClient.chat(anyList(), anyString(), eq(List.of()), anyString(), anyInt())).thenReturn(ChatTurn.text(implResponse));
        when(toolExecutionService.executeFileTool(any(), any(), any()))
                .thenReturn(new ToolResult(true, 0, "ok", ""));
        when(toolExecutionService.executeTool(any(), any(), any()))
                .thenReturn(new ToolResult(true, 0, "BUILD SUCCESS", ""));
        when(workspace.commitAndPush(eq("ai-agent/issue-260"), anyString(), eq(true))).thenReturn(true);

        service.handleIssueComment(payload);

        // Branch and commit message name the issue the session implements, not the PR.
        ArgumentCaptor<String> commitMessage = ArgumentCaptor.forClass(String.class);
        verify(workspace).commitAndPush(eq("ai-agent/issue-260"), commitMessage.capture(), eq(true));
        assertThat(commitMessage.getValue()).contains("#260").doesNotContain("#261");
        verify(sessionService).setBranchName(session, "ai-agent/issue-260");
        // The reply stays on the thread the user commented in — including the status comment the
        // strategy edits while the tools run, which goes to the pull request's conversation.
        verify(repositoryClient).postIssueComment(eq("testowner"), eq("testrepo"), eq(261L),
                contains("additional changes"));
        verify(repositoryClient).postPullRequestComment(eq("testowner"), eq("testrepo"), eq(261L),
                contains("Implemented"));
        ArgumentCaptor<String> statusBodies = ArgumentCaptor.forClass(String.class);
        verify(repositoryClient, atLeastOnce()).updatePullRequestComment(eq("testowner"), eq("testrepo"),
                eq(261L), eq(statusId), statusBodies.capture());
        assertThat(statusBodies.getValue())
                .contains("✅ **Validation passed**: mvn compile")
                .contains("**State:** ✅ Completed");
        verify(repositoryClient, never()).postIssueComment(eq("testowner"), eq("testrepo"),
                eq(260L), anyString());
    }

    /**
     * A follow-up that runs before the pull request exists. The branch, the commit and the pull
     * request this run opens all name the issue, while the replies stay on the thread the comment
     * arrived on.
     */
    @Test
    void handleIssueComment_beforeThePullRequestExists_opensItForTheIssue() {
        WebhookPayload payload = createCommentPayload("Please finish the implementation", 260L);

        AgentSession session = new AgentSession("testowner", "testrepo", 260L, "Add new feature X");
        session.setStatus(AgentSession.AgentSessionStatus.IN_PROGRESS);

        when(sessionService.getSessionByIssue("testowner", "testrepo", 260L)).thenReturn(Optional.of(session));
        when(sessionService.compactContextWindow(any())).thenReturn(session);
        when(repositoryClient.getDefaultBranch("testowner", "testrepo")).thenReturn("main");
        when(promptService.getSystemPrompt("agent")).thenReturn("You are an agent");
        when(sessionService.toAiMessages(any())).thenReturn(new ArrayList<>(List.of(
                AiMessage.builder().role("user").content("Please finish the implementation").build())));
        when(workspaceService.prepareWorkspace(eq(repositoryPlatform), eq("testowner"), eq("testrepo"),
                eq("main"), isNull())).thenReturn(WorkspaceResult.success(workspace));

        String implResponse = """
                ```json
                {
                  "summary": "Implemented",
                  "runTools": [
                    {"id": "pr-001", "tool": "patch-file", "args": ["src/F.java", "old", "new"]},
                    {"id": "pr-002", "tool": "mvn", "args": ["compile"]}
                  ]
                }
                ```
                """;
        when(aiClient.chat(anyList(), anyString(), eq(List.of()), anyString(), anyInt())).thenReturn(ChatTurn.text(implResponse));
        when(toolExecutionService.executeFileTool(any(), any(), any()))
                .thenReturn(new ToolResult(true, 0, "ok", ""));
        when(toolExecutionService.executeTool(any(), any(), any()))
                .thenReturn(new ToolResult(true, 0, "BUILD SUCCESS", ""));
        when(workspace.commitAndPush(eq("ai-agent/issue-260"), anyString(), eq(true))).thenReturn(true);
        when(repositoryClient.createPullRequest(eq("testowner"), eq("testrepo"), anyString(), anyString(),
                anyString(), anyString())).thenReturn(261L);

        service.handleIssueComment(payload);

        verify(sessionService).setBranchName(session, "ai-agent/issue-260");
        verify(workspace).commitAndPush(eq("ai-agent/issue-260"),
                contains("follow-up for #260"), eq(true));
        // The pull request this run opens is the issue's, not the number the comment came from.
        ArgumentCaptor<String> prTitle = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> prBody = ArgumentCaptor.forClass(String.class);
        verify(repositoryClient).createPullRequest(eq("testowner"), eq("testrepo"),
                prTitle.capture(), prBody.capture(), eq("ai-agent/issue-260"), eq("main"));
        assertThat(prTitle.getValue()).contains("fixes #260").doesNotContain("#261");
        assertThat(prBody.getValue()).contains("#260");
        verify(sessionService).setPrNumber(session, 261L);
        // Everything the run says lands on the thread the comment came from.
        verify(repositoryClient, never()).postIssueComment(anyString(), anyString(),
                eq(261L), anyString());
    }

    /**
     * A follow-up may arrive after compaction, when the persisted history no longer holds the
     * specification. The prompt must still state the task, so the issue is re-read and put in
     * front of the comment thread.
     */
    @Test
    void handleIssueComment_promptCarriesTheIssueSpecification() {
        WebhookPayload payload = createCommentPayload("Please adjust the page size");

        AgentSession session = new AgentSession("testowner", "testrepo", 42L, "Add new feature X");
        session.setBranchName("ai-agent/issue-42");
        session.setPrNumber(1L);
        session.setStatus(AgentSession.AgentSessionStatus.PR_CREATED);

        when(sessionService.getSessionByIssue("testowner", "testrepo", 42L)).thenReturn(Optional.of(session));
        when(sessionService.compactContextWindow(any())).thenReturn(session);
        when(repositoryClient.getIssueDetails("testowner", "testrepo", 42L))
                .thenReturn(Optional.of(new IssueDetails(42L, "Add new feature X", "Acceptance: page size 20",
                        null, null, null)));
        when(repositoryClient.getDefaultBranch("testowner", "testrepo")).thenReturn("main");
        when(promptService.getSystemPrompt("agent")).thenReturn("You are an agent");
        when(sessionService.toAiMessages(any())).thenReturn(new ArrayList<>());
        when(workspaceService.prepareWorkspace(eq(repositoryPlatform), eq("testowner"), eq("testrepo"),
                eq("ai-agent/issue-42"), isNull())).thenReturn(WorkspaceResult.success(workspace));

        String implResponse = """
                ```json
                {
                  "summary": "Adjusted the page size",
                  "runTools": [
                    {"id": "s-001", "tool": "patch-file", "args": ["src/Page.java", "10", "20"]},
                    {"id": "s-002", "tool": "mvn", "args": ["compile"]}
                  ]
                }
                ```
                """;
        when(aiClient.chat(anyList(), anyString(), eq(List.of()), anyString(), anyInt())).thenReturn(ChatTurn.text(implResponse));
        when(toolExecutionService.executeFileTool(any(), any(), any()))
                .thenReturn(new ToolResult(true, 0, "ok", ""));
        when(toolExecutionService.executeTool(any(), any(), any()))
                .thenReturn(new ToolResult(true, 0, "BUILD SUCCESS", ""));
        when(workspace.commitAndPush(any(), any(), anyBoolean())).thenReturn(true);

        service.handleIssueComment(payload);

        ArgumentCaptor<String> prompt = ArgumentCaptor.forClass(String.class);
        verify(aiClient, atLeastOnce()).chat(anyList(), prompt.capture(), eq(List.of()), anyString(), anyInt());
        assertThat(prompt.getValue()).contains("**Title**: Add new feature X");
        assertThat(prompt.getValue()).contains("Acceptance: page size 20");
        assertThat(prompt.getValue()).contains("Please adjust the page size");
        assertThat(prompt.getValue().indexOf("## Issue"))
                .isLessThan(prompt.getValue().indexOf("## New User Comment"));
    }

    /**
     * The full reported sequence, driven through the real {@link
     * org.remus.giteabot.agent.loop.AgentLoop} + strategy: {@code cat} -> the answer ->
     * the nudge -> a re-answer. The post-nudge reply is what gets published, which is
     * why the nudge demands the answer be written out again in full.
     */
    @Test
    void handleIssueAssigned_readOnlySequence_publishesThePostNudgeReply() {
        WebhookPayload payload = createIssuePayload();
        stubReadOnlyRun();
        String answer = "docker-compose.yaml declares ollama, gitea and postgres; ollama publishes no port.";
        doReturn(catTurn("docker-compose.yaml"),
                new ChatTurn(answer, List.of(), StopReason.END_TURN, 100L, 20L),
                new ChatTurn("As stated above, see the file listing.", List.of(), StopReason.END_TURN, 120L, 6L))
                .when(aiClient).chat(anyList(), anyString(), anyList(), anyString(), anyInt());

        service.handleIssueAssigned(payload);

        assertThat(postedComments()).anySatisfy(comment -> {
            assertThat(comment).contains("I did not make any code changes");
            assertThat(comment).contains("As stated above, see the file listing.");
        });
        assertThat(postedComments()).noneSatisfy(comment -> assertThat(comment).contains(answer));
        verify(sessionService).setStatus(any(), eq(AgentSession.AgentSessionStatus.ANSWERED));
        verify(workspace, never()).commitAndPush(any(), any(), anyBoolean());
        verify(repositoryClient, never()).createPullRequest(any(), any(), any(), any(), any(), any());
        // The cat round really ran against the workspace.
        verify(toolExecutionService).executeContextTool(eq(workspace), eq("cat"),
                eq(List.of("docker-compose.yaml")));
    }

    /**
     * The same sequence with an unusable re-answer: the complete answer given before the
     * nudge is published instead of failing a run that had already answered.
     */
    @Test
    void handleIssueAssigned_readOnlySequenceWithBlankReAnswer_publishesThePreNudgeAnswer() {
        WebhookPayload payload = createIssuePayload();
        stubReadOnlyRun();
        String answer = "docker-compose.yaml declares ollama, gitea and postgres; ollama publishes no port.";
        doReturn(catTurn("docker-compose.yaml"),
                new ChatTurn(answer, List.of(), StopReason.END_TURN, 100L, 20L),
                new ChatTurn("", List.of(), StopReason.END_TURN, 120L, 0L))
                .when(aiClient).chat(anyList(), anyString(), anyList(), anyString(), anyInt());

        service.handleIssueAssigned(payload);

        assertThat(postedComments()).anySatisfy(comment -> {
            assertThat(comment).contains("I did not make any code changes");
            assertThat(comment).contains(answer);
        });
        verify(sessionService).setStatus(any(), eq(AgentSession.AgentSessionStatus.ANSWERED));
        verify(workspace, never()).commitAndPush(any(), any(), anyBoolean());
        verify(repositoryClient, never()).createPullRequest(any(), any(), any(), any(), any(), any());
    }

    private void stubPreparedWorkspace() {
        when(repositoryClient.getDefaultBranch("testowner", "testrepo")).thenReturn("main");
        when(repositoryClient.getRepositoryTree("testowner", "testrepo", "main")).thenReturn(List.of());
        when(promptService.getSystemPrompt("agent")).thenReturn("You are an agent");
        when(workspaceService.prepareWorkspace(eq(repositoryPlatform), any(), any(), any(), any()))
                .thenReturn(WorkspaceResult.success(workspace));
    }

    /** Wiring common to the read-only runs above: clean workspace, native client, real cat. */
    private void stubReadOnlyRun() {
        stubPreparedWorkspace();
        when(workspace.hasUncommittedChanges()).thenReturn(false);
        when(aiClient.supportsNativeTools()).thenReturn(true);
        lenient().when(toolExecutionService.executeContextTool(eq(workspace), eq("cat"), anyList()))
                .thenReturn(new ToolResult(true, 0, "version: '3'\nservices:\n  ollama:\n", ""));
    }

    /** Every comment posted on the test issue, in order. */
    private List<String> postedComments() {
        ArgumentCaptor<String> comments = ArgumentCaptor.forClass(String.class);
        verify(repositoryClient, atLeastOnce()).postIssueComment(eq("testowner"), eq("testrepo"),
                any(), comments.capture());
        return comments.getAllValues();
    }

    // ---- helpers ----

    /**
     * A native round that reads one file with {@code cat} — the read-only first step of the
     * reported issue #417 sequence.
     */
    private static ChatTurn catTurn(String path) {
        var args = JsonNodeFactory.instance.objectNode();
        args.put("path", path);
        return new ChatTurn("", List.of(new ToolCall("call-cat", "cat", args)),
                StopReason.TOOL_USE, 100L, 10L);
    }

    private WebhookPayload createCommentPayload(String commentBody) {
        return createCommentPayload(commentBody, 42L);
    }

    /**
     * @param number the number the comment is attached to: the issue number on an issue, but the
     *               pull-request number on a PR — both share one number line.
     */
    private WebhookPayload createCommentPayload(String commentBody, long number) {
        WebhookPayload payload = new WebhookPayload();

        WebhookPayload.Comment comment = new WebhookPayload.Comment();
        comment.setId(CommentId.NumericCommentId.of(100L));
        comment.setBody(commentBody);
        payload.setComment(comment);

        WebhookPayload.Issue issue = new WebhookPayload.Issue();
        issue.setNumber(number);
        issue.setTitle("Add new feature X");
        issue.setBody("Please implement feature X");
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

    // ---- re-assignment with an existing session (#764) ----

    @Test
    void handleIssueAssigned_failedSession_restartsItAndStartsANewRun() {
        WebhookPayload payload = createIssuePayload();
        AgentSession failed = new AgentSession("testowner", "testrepo", 42L, "Add new feature X");
        failed.setId(5L);
        failed.setStatus(AgentSession.AgentSessionStatus.FAILED);
        when(sessionService.getSessionByIssue("testowner", "testrepo", 42L)).thenReturn(Optional.of(failed));
        when(sessionService.restartFailedSession("testowner", "testrepo", 42L,
                AgentSession.AgentSessionType.CODING)).thenReturn(Optional.of(failed));
        when(repositoryClient.getDefaultBranch("testowner", "testrepo")).thenReturn("main");
        // The run is cut short at the workspace; reaching it proves a run was started.
        when(workspaceService.prepareWorkspace(eq(repositoryPlatform), eq("testowner"), eq("testrepo"),
                eq("main"), isNull())).thenReturn(WorkspaceResult.failure("clone failed"));

        service.handleIssueAssigned(payload);

        verify(sessionService, never()).createSession(anyString(), anyString(), any(), anyString());
        verify(sessionService).restartFailedSession("testowner", "testrepo", 42L,
                AgentSession.AgentSessionType.CODING);
        verify(workspaceService).prepareWorkspace(eq(repositoryPlatform), eq("testowner"), eq("testrepo"),
                eq("main"), isNull());
    }

    @Test
    void handleIssueAssigned_sessionStillRunning_isSkippedAndToldOnTheIssue() {
        WebhookPayload payload = createIssuePayload();
        AgentSession running = new AgentSession("testowner", "testrepo", 42L, "Add new feature X");
        running.setStatus(AgentSession.AgentSessionStatus.IN_PROGRESS);
        when(sessionService.getSessionByIssue("testowner", "testrepo", 42L)).thenReturn(Optional.of(running));
        when(sessionService.restartFailedSession("testowner", "testrepo", 42L,
                AgentSession.AgentSessionType.CODING)).thenReturn(Optional.empty());

        service.handleIssueAssigned(payload);

        verify(sessionService, never()).createSession(anyString(), anyString(), any(), anyString());
        verify(workspaceService, never()).prepareWorkspace(any(), anyString(), anyString(), anyString(), any());
        ArgumentCaptor<String> comment = ArgumentCaptor.forClass(String.class);
        verify(repositoryClient).postIssueComment(eq("testowner"), eq("testrepo"), eq(42L), comment.capture());
        assertThat(comment.getValue()).contains("IN_PROGRESS");
    }

    private WebhookPayload createIssuePayload() {
        WebhookPayload payload = new WebhookPayload();

        WebhookPayload.Owner assignee = new WebhookPayload.Owner();
        assignee.setLogin("ai_bot");

        WebhookPayload.Issue issue = new WebhookPayload.Issue();
        issue.setNumber(42L);
        issue.setTitle("Add new feature X");
        issue.setBody("Please implement feature X that does Y and Z");
        issue.setAssignee(assignee);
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

    private IssueImplementationService createServiceWithMcp() {
        AgentConfigProperties agentConfig = new AgentConfigProperties();
        agentConfig.setEnabled(true);
        agentConfig.setMaxFiles(10);
        agentConfig.setBranchPrefix("ai-agent/");
        McpToolCatalog catalog = new McpToolCatalog(List.of(new McpToolDefinition(
                "github",
                "list_issues",
                "list_issues",
                "List issues",
                Map.of(),
                "mcp:github:list_issues"
        )));
        IssueImplementationContext context = new IssueImplementationContext(
                repositoryPlatform, aiClient, null, mcpOrchestrationService, null, catalog, null, 200_000, null);
        return new IssueImplementationService(context, collaborators(agentConfig));
    }

    private AgentCollaborators collaborators(AgentConfigProperties agentConfig) {
        return new AgentCollaborators(promptService, agentConfig, sessionService,
                toolExecutionService, toolCatalog, workspaceService, null);
    }
}
