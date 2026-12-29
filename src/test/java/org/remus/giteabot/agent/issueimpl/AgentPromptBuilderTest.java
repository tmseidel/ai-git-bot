package org.remus.giteabot.agent.issueimpl;

import java.time.Instant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.remus.giteabot.agent.model.ImplementationPlan;
import org.remus.giteabot.agent.tools.model.ToolResult;
import org.remus.giteabot.config.AgentConfigProperties;
import org.remus.giteabot.repository.model.IssueAuthor;
import org.remus.giteabot.repository.model.IssueComment;
import org.remus.giteabot.repository.model.RepositoryTreeEntry;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class AgentPromptBuilderTest {

    private AgentPromptBuilder builder;

    @BeforeEach
    void setUp() {
        builder = new AgentPromptBuilder();
    }

    @Test
    void buildTreeContext_withFiles_formatsTree() {
        List<RepositoryTreeEntry> tree = List.of(
                new RepositoryTreeEntry("src/Main.java", RepositoryTreeEntry.Type.FILE),
                new RepositoryTreeEntry("README.md", RepositoryTreeEntry.Type.FILE),
                new RepositoryTreeEntry("src", RepositoryTreeEntry.Type.DIRECTORY)
        );

        String context = builder.buildTreeContext(tree);

        assertThat(context).contains("src/Main.java");
        assertThat(context).contains("README.md");
        // tree type entries are not listed as files
        assertThat(context).doesNotContain("  src\n");
    }

    @Test
    void buildTreeContext_emptyTree_returnsMessage() {
        String context = builder.buildTreeContext(List.of());
        assertThat(context).contains("No files found");
    }

    @Test
    void buildTreeContext_nullTree_returnsMessage() {
        String context = builder.buildTreeContext(null);
        assertThat(context).contains("No files found");
    }

    @Test
    void buildTreeContext_usesConfiguredMaxTreeFiles() {
        AgentConfigProperties.ContextConfig contextConfig = new AgentConfigProperties.ContextConfig();
        contextConfig.setMaxTreeFiles(1);
        AgentPromptBuilder limitedBuilder = new AgentPromptBuilder(contextConfig);

        String context = limitedBuilder.buildTreeContext(List.of(
                new RepositoryTreeEntry("src/Main.java", RepositoryTreeEntry.Type.FILE),
                new RepositoryTreeEntry("src/Other.java", RepositoryTreeEntry.Type.FILE)
        ));

        assertThat(context).contains("src/Main.java");
        assertThat(context).doesNotContain("src/Other.java");
        assertThat(context).contains("truncated");
    }

    @Test
    void buildFileRequestPrompt_includesIssueAndTree() {
        String prompt = builder.buildFileRequestPrompt("Fix bug", "Description of bug", "  src/Main.java\n");

        assertThat(prompt).contains("Fix bug");
        assertThat(prompt).contains("Description of bug");
        assertThat(prompt).contains("src/Main.java");
        assertThat(prompt).contains("requestFiles");
        assertThat(prompt).contains("requestTools");
        assertThat(prompt).contains("git-blame");
    }

    @Test
    void buildFileRequestPrompt_withIssueComments_includesComments() {
        String prompt = builder.buildFileRequestPrompt(
                "Fix bug", "Description of bug", "Comment by alice: please handle edge case", "  src/Main.java\n");

        assertThat(prompt).contains("## Issue Comments");
        assertThat(prompt).contains("please handle edge case");
    }

    @Test
    void buildFileRequestPrompt_nullBody_usesNone() {
        String prompt = builder.buildFileRequestPrompt("Fix bug", null, "  src/Main.java\n");

        assertThat(prompt).contains("(none)");
    }

    @Test
    void buildImplementationPromptWithContext_includesAllSections() {
        String prompt = builder.buildImplementationPromptWithContext(
                "Add feature", "Feature description", "tree context", "file contents");

        assertThat(prompt).contains("Add feature");
        assertThat(prompt).contains("Feature description");
        assertThat(prompt).contains("tree context");
        assertThat(prompt).contains("file contents");
        assertThat(prompt).contains("requestTools");
    }

    /** Many models otherwise validate in a reply of its own, which doubles the rounds of a task. */
    @Test
    void buildImplementationPromptWithContext_asksForChangesAndValidationInOneMessage() {
        String prompt = builder.buildImplementationPromptWithContext("Add feature", "", "", "");

        assertThat(prompt).containsSubsequence(
                "all file changes of the step", "the validation call", "Send them together");
    }

    @Test
    void buildImplementationPromptWithContext_withIssueComments_includesComments() {
        String prompt = builder.buildImplementationPromptWithContext(
                "Add feature", "Feature description", "Comment by bob: keep compatibility", "tree context", "file contents");

        assertThat(prompt).contains("## Issue Comments");
        assertThat(prompt).contains("keep compatibility");
    }

    @Test
    void buildContinuationPrompt_withIssueComments_includesDiscussionContext() {
        String result = builder.buildContinuationPrompt(null, null,
                "Please continue", "Comment by alice: original clarification");

        assertThat(result).contains("## New User Comment");
        assertThat(result).contains("Please continue");
        assertThat(result).contains("## Current Issue Comments");
        assertThat(result).contains("original clarification");
    }

    @Test
    void buildContinuationPrompt_asksForChangesAndValidationInOneMessage() {
        String prompt = builder.buildContinuationPrompt("Add pagination", "Page size 20", "Please continue", "");

        assertThat(prompt).containsSubsequence("## Current Issue Comments", "## Next Step",
                "If the new user comment needs repository changes",
                "all file changes of the step", "the validation call", "Send them together");
    }

    @Test
    void buildContinuationPrompt_withIssue_statesTheTaskBeforeTheDiscussion() {
        String result = builder.buildContinuationPrompt(
                "Add pagination", "Acceptance: page size 20, offset 0-based",
                "Please continue", "### Comment 1 by alice\nLooks good so far");

        assertThat(result).contains("**Title**: Add pagination");
        assertThat(result).contains("Acceptance: page size 20, offset 0-based");
        assertThat(result).contains("Please continue");
        assertThat(result).contains("Looks good so far");
        // A prompt that has to be cut must lose discussion, never the task.
        assertThat(result.indexOf("## Issue")).isLessThan(result.indexOf("## New User Comment"));
        assertThat(result.indexOf("## New User Comment"))
                .isLessThan(result.indexOf("## Current Issue Comments"));
    }

    @Test
    void buildContinuationPrompt_truncatesALongIssueBodyButKeepsTheComment() {
        AgentConfigProperties.ContextConfig contextConfig = new AgentConfigProperties.ContextConfig();
        contextConfig.setMaxSingleIssueCommentChars(20);
        AgentPromptBuilder limitedBuilder = new AgentPromptBuilder(contextConfig);
        String longBody = "Specification ".repeat(20);

        String result = limitedBuilder.buildContinuationPrompt(
                "Add pagination", longBody, "Please continue", "### Comment 1 by alice\nok");

        assertThat(result).contains("...(comment truncated)");
        assertThat(result).doesNotContain(longBody);
        assertThat(result).contains("Please continue");
        assertThat(result).contains("## Current Issue Comments");
    }

    @Test
    void buildContinuationPrompt_withoutIssue_keepsTheDiscussionOnlyPrompt() {
        String result = builder.buildContinuationPrompt(null, null,
                "Please continue", "### Comment 1 by alice\nok");

        assertThat(result).doesNotContain("## Issue");
        assertThat(result).startsWith("## New User Comment");
    }

    @Test
    void buildIssueCommentsContext_namesAuthorAndTime() {
        List<IssueComment> comments = List.of(
                new IssueComment(new IssueAuthor("1", "alice", null), "Please preserve existing API behavior",
                        Instant.parse("2026-05-13T10:00:00Z")),
                new IssueComment(new IssueAuthor("2", null, "Bob"), "Comment by an author without username",
                        null),
                new IssueComment(null, "Comment without author", null));

        String result = builder.buildIssueCommentsContext(comments);

        assertThat(result).contains("### Comment 1 by alice at 2026-05-13T10:00:00Z\nPlease preserve existing API behavior");
        assertThat(result).contains("### Comment 2 by Bob\nComment by an author without username");
        assertThat(result).contains("### Comment 3 by unknown\nComment without author");
    }

    @Test
    void buildIssueCommentsContext_usesConfiguredCommentLimits() {
        AgentConfigProperties.ContextConfig contextConfig = new AgentConfigProperties.ContextConfig();
        contextConfig.setMaxIssueComments(1);
        contextConfig.setMaxSingleIssueCommentChars(12);
        AgentPromptBuilder limitedBuilder = new AgentPromptBuilder(contextConfig);

        String result = limitedBuilder.buildIssueCommentsContext(List.of(
                new IssueComment(new IssueAuthor(null, "alice", null), "First comment is very long", null),
                new IssueComment(new IssueAuthor(null, "bob", null), "Second comment", null)
        ));

        assertThat(result).contains("alice");
        assertThat(result).contains("First commen");
        assertThat(result).contains("comment truncated");
        assertThat(result).doesNotContain("Second comment");
        assertThat(result).contains("Additional issue comments omitted");
    }

    @Test
    void buildMissingToolFeedback_containsInstructions() {
        String result = builder.buildMissingToolFeedback();

        assertThat(result).contains("Missing Tool Requests");
        assertThat(result).contains("runTools");
        assertThat(result).contains("write-file");
    }

    @Test
    void buildNativeNoToolCallFeedback_namesBothExits_andDropsTheJsonProtocol() {
        String result = builder.buildNativeNoToolCallFeedback();

        // Exit 1: do the work through the function-calling API.
        assertThat(result).contains("call the tools");
        assertThat(result).contains("build or test tool");
        // Changes and validation belong in one reply, as in the issue prompt.
        assertThat(result).containsSubsequence("in one message", "first the file changes", "build or test tool");
        // Exit 2: a task that needs no change ends with a plain-text answer.
        assertThat(result).contains("no repository change");
        assertThat(result).contains("plain text");
        assertThat(result).contains("no pull request is opened");
        // The earlier reply is not published on its own: the model is told to restate the
        // whole answer instead of referring back to it.
        assertThat(result).contains("Write that answer out in full");
        assertThat(result).contains("do not refer back to an earlier message");
        // The legacy JSON envelope instruction must not leak into NATIVE mode.
        assertThat(result).doesNotContain("runTools");
    }

    // ---- buildMultiToolFeedback tests ----

    @Test
    void buildMultiToolFeedback_singleSuccessfulTool_containsIdAndSuccess() {
        ImplementationPlan.ToolRequest req = ImplementationPlan.ToolRequest.builder()
                .id("build").tool("mvn").args(List.of("compile", "-q")).build();
        ToolResult result = new ToolResult(true, 0, "BUILD SUCCESS", "");

        String feedback = builder.buildMultiToolFeedback(List.of(req), List.of(result));

        assertThat(feedback).contains("Result for `build`");
        assertThat(feedback).contains("mvn compile -q");
        assertThat(feedback).contains("Success");
        assertThat(feedback).doesNotContain("Fix the errors");
    }

    @Test
    void buildMultiToolFeedback_twoToolsOneFailed_indicatesFailure() {
        ImplementationPlan.ToolRequest req1 = ImplementationPlan.ToolRequest.builder()
                .id("build").tool("mvn").args(List.of("compile")).build();
        ImplementationPlan.ToolRequest req2 = ImplementationPlan.ToolRequest.builder()
                .id("test").tool("mvn").args(List.of("test")).build();
        ToolResult ok = new ToolResult(true, 0, "OK", "");
        ToolResult fail = new ToolResult(false, 1, "FAILED", "");

        String feedback = builder.buildMultiToolFeedback(List.of(req1, req2), List.of(ok, fail));

        assertThat(feedback).contains("Result for `build`");
        assertThat(feedback).contains("Result for `test`");
        assertThat(feedback).contains("Success");
        assertThat(feedback).contains("Failed");
        assertThat(feedback).contains("Fix the errors");
        assertThat(feedback).contains("runTools");
    }

    @Test
    void buildMultiToolFeedback_emptyList_returnsEmpty() {
        assertThat(builder.buildMultiToolFeedback(null, List.of())).isEmpty();
        assertThat(builder.buildMultiToolFeedback(List.of(), List.of())).isEmpty();
    }

    @Test
    void buildToolFeedback_delegatesToMultiTool() {
        ImplementationPlan.ToolRequest req = ImplementationPlan.ToolRequest.builder()
                .id("b").tool("gradle").args(List.of("build")).build();
        ToolResult result = new ToolResult(false, 1, "error output", "");

        String single = builder.buildToolFeedback(req, result);
        String multi = builder.buildMultiToolFeedback(List.of(req), List.of(result));

        assertThat(single).isEqualTo(multi);
    }
}
