package org.remus.giteabot.agent.tools;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentMatchers;
import org.remus.giteabot.agent.codeexecution.CodeExecutionScope;
import org.remus.giteabot.agent.codeexecution.ProcessPythonExecutionService;
import org.remus.giteabot.agent.codeexecution.PythonExecutionOutcome;
import org.remus.giteabot.agent.codeexecution.PythonExecutionService;
import org.remus.giteabot.agent.model.ImplementationPlan;
import org.remus.giteabot.agent.shared.AgentJackson;
import org.remus.giteabot.agent.tools.model.ToolCallContext;
import org.remus.giteabot.agent.tools.model.ToolRole;
import org.remus.giteabot.agent.validation.Workspace;
import org.remus.giteabot.agent.tools.model.ToolResult;
import org.remus.giteabot.ai.model.ToolDescriptor;
import org.remus.giteabot.config.AgentConfigProperties;
import org.remus.giteabot.mcp.McpOrchestrationService;
import org.remus.giteabot.mcp.McpToolCatalog;
import org.remus.giteabot.mcp.McpToolDefinition;
import org.remus.giteabot.prworkflow.agentreview.DiffSummary;
import org.remus.giteabot.repository.RepositoryApiClient;
import org.remus.giteabot.repository.model.IssueAuthor;
import org.remus.giteabot.repository.model.IssueDetails;
import tools.jackson.databind.JsonNode;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.remus.giteabot.agent.codeexecution.PythonTestSupport.assumePython3;

/**
 * Unit tests of {@link AgentToolRouter}, grouped by concern: the built-in tool whitelist, the
 * {@code pr-diff} rendering, a sandboxed program's nested tool calls, and the truncation of
 * {@code execute-code} output.
 */
class AgentToolRouterTest {

    private static final AgentConfigProperties CONFIG = new AgentConfigProperties();

    private static JsonNode node(String json) {
        return AgentJackson.mapper().readTree(json);
    }

    @Nested
    class Whitelist {

        private final ToolCatalog catalog = new ToolCatalog(new AgentConfigProperties());

        @Test
        void reviewDeniesMutationsUnknownToolsAndUnselectedMcpBeforeDispatch() {
            ToolExecutionService executor = mock(ToolExecutionService.class);
            McpOrchestrationService mcp = mock(McpOrchestrationService.class);
            var router = newRouter(executor, Set.of("cat", "branch-switcher", "write-file", "unknown"),
                    McpToolCatalog.empty(), mcp);
            for (String tool : List.of("branch-switcher", "write-file", "unknown", "server.delete")) {
                assertThat(router.execute(AgentToolRouter.Mode.REVIEW, ctx(tool, List.of())).success()).isFalse();
            }
            verifyNoInteractions(executor, mcp);
            assertThat(catalog.nativeDescriptors(ToolRole.REVIEW, McpToolCatalog.empty(),
                    Set.of("cat", "branch-switcher", "write-file"))).extracting(ToolDescriptor::name).containsExactly("cat");
            assertThat(catalog.nativeDescriptors(ToolRole.REVIEW, McpToolCatalog.empty(), null)).isEmpty();
        }

        @Test
        void reviewAllowsConfiguredReadOnlyTool() {
            ToolExecutionService executor = mock(ToolExecutionService.class);
            when(executor.executeContextTool(any(), any(), any())).thenReturn(new ToolResult(true, 0, "read", ""));
            var router = newRouter(executor, Set.of("cat"), McpToolCatalog.empty(), null);
            assertThat(router.execute(AgentToolRouter.Mode.REVIEW, ctx("cat", List.of("README.md"))).success()).isTrue();
            verify(executor).executeContextTool(any(), eqStr("cat"), eqArgs("README.md"));
        }

        @Test
        void reviewAllowsOnlyTheExplicitlySelectedQualifiedMcpName() {
            var executor = mock(ToolExecutionService.class);
            var orchestration = mock(McpOrchestrationService.class);
            var selected = new McpToolCatalog(List.of(new McpToolDefinition(
                    "srv", "read", "Read", "read", Map.of(), "srv.read")));
            when(orchestration.isMcpTool(any(), any())).thenReturn(true);
            when(orchestration.executeTool(any(), any(), any(), any())).thenReturn(new ToolResult(true, 0, "read", ""));
            var router = newRouter(executor, Set.of(), selected, orchestration);
            assertThat(router.execute(AgentToolRouter.Mode.REVIEW, ctx("read", List.of())).success()).isFalse();
            assertThat(router.execute(AgentToolRouter.Mode.REVIEW, ctx("srv.read", List.of())).success()).isTrue();
            verify(orchestration).executeTool(any(), any(), eqStr("srv.read"), any());
            verifyNoInteractions(executor);
        }

        @Test
        void execute_allowedBuiltin_passesThroughToExecutor() {
            ToolExecutionService tes = mock(ToolExecutionService.class);
            when(tes.executeContextTool(any(), any(), any()))
                    .thenReturn(new ToolResult(true, 0, "ok", ""));
            AgentToolRouter router = newRouter(tes, Set.of("cat"), McpToolCatalog.empty(), null);

            ToolResult res = router.execute(AgentToolRouter.Mode.CODING,
                    ctx("cat", List.of("README.md")));

            assertThat(res.success()).isTrue();
            verify(tes).executeContextTool(any(), eqStr("cat"), eqArgs("README.md"));
        }

        @Test
        void execute_disallowedBuiltin_isDeniedWithoutDispatch() {
            ToolExecutionService tes = mock(ToolExecutionService.class);
            AgentToolRouter router = newRouter(tes, Set.of("cat"), McpToolCatalog.empty(), null);

            ToolResult res = router.execute(AgentToolRouter.Mode.CODING,
                    ctx("write-file", List.of("X.java", "x")));

            assertThat(res.success()).isFalse();
            assertThat(res.error()).contains("not enabled for this bot");
            verify(tes, never()).executeFileTool(any(), any(), any());
        }

        @Test
        void execute_nullWhitelist_disablesGatingForCompatibility() {
            ToolExecutionService tes = mock(ToolExecutionService.class);
            when(tes.executeFileTool(any(), any(), any()))
                    .thenReturn(new ToolResult(true, 0, "ok", ""));
            AgentToolRouter router = newRouter(tes, null, McpToolCatalog.empty(), null);

            ToolResult res = router.execute(AgentToolRouter.Mode.CODING,
                    ctx("write-file", List.of("X.java", "x")));

            assertThat(res.success()).isTrue();
            verify(tes).executeFileTool(any(), eqStr("write-file"), any());
        }

        @Test
        void execute_mcpTool_isNotGatedByBuiltinWhitelist() {
            ToolExecutionService tes = mock(ToolExecutionService.class);
            McpOrchestrationService orchestration = mock(McpOrchestrationService.class);
            McpToolCatalog mcp = new McpToolCatalog(List.of(new McpToolDefinition(
                    "srv", "do", "Do", "d", Map.of(), "srv.do")));
            when(orchestration.isMcpTool(any(), any())).thenReturn(true);
            when(orchestration.executeTool(any(), any(), any(), any()))
                    .thenReturn(new ToolResult(true, 0, "mcp-ok", ""));
            AgentToolRouter router = newRouter(tes, Set.of("cat"), mcp, orchestration);

            ToolResult res = router.execute(AgentToolRouter.Mode.CODING,
                    ctx("srv.do", List.of()));

            assertThat(res.success()).isTrue();
            verify(orchestration).executeTool(any(), any(), eqStr("srv.do"), any());
        }

        @Test
        void execute_writerMode_gatesGetIssueAgainstWhitelist() {
            ToolExecutionService tes = mock(ToolExecutionService.class);
            AgentToolRouter router = newRouter(tes, Set.of("cat"), McpToolCatalog.empty(), null);

            ToolResult res = router.execute(AgentToolRouter.Mode.WRITER,
                    ctx("get-issue", List.of("12")));

            assertThat(res.success()).isFalse();
            assertThat(res.error()).contains("not enabled for this bot");
        }

        /**
         * The advertised surface and the dispatch gate have to agree: a review run that lists tools it
         * would then refuse only makes the model ask for what it cannot have.
         */
        @Test
        void availableTools_reviewSharesTheReadOnlyGate() {
            AgentToolRouter router = newRouter(mock(ToolExecutionService.class),
                    Set.of("cat", "execute-code", "write-file", "branch-switcher", "mvn"),
                    McpToolCatalog.empty(), null);

            assertThat(router.availableTools(AgentToolRouter.Mode.REVIEW))
                    .extracting(ToolDescriptor::name)
                    .contains("cat")
                    .doesNotContain("write-file", "branch-switcher", "mvn");

            assertThat(router.availableTools(AgentToolRouter.Mode.CODING))
                    .extracting(ToolDescriptor::name)
                    .contains("execute-code", "write-file", "branch-switcher", "mvn");
        }

        /**
         * A review-output tool writes the review draft, not the workspace. It must be refused here and
         * never reach a file, context or validation executor — a repository router that treated the
         * name as unknown would try to run it and report a misleading "tool is not implemented".
         */
        @Test
        void execute_reviewOutputTool_isRefusedInsteadOfDispatched() {
            ToolExecutionService tes = mock(ToolExecutionService.class);
            McpOrchestrationService orchestration = mock(McpOrchestrationService.class);
            AgentToolRouter router = newRouter(tes, null, McpToolCatalog.empty(), orchestration);

            for (String tool : List.of("review-upsert-finding", "review-get-draft", "review-complete")) {
                ToolResult res = router.execute(AgentToolRouter.Mode.REVIEW, ctx(tool, List.of("{}")));
                assertThat(res.success()).as(tool).isFalse();
                assertThat(res.error()).contains("review draft");
            }
            verifyNoInteractions(tes, orchestration);
        }

        private AgentToolRouter newRouter(ToolExecutionService tes, Set<String> allowed,
                                          McpToolCatalog mcpCatalog,
                                          McpOrchestrationService mcpOrchestration) {
            return new AgentToolRouter(tes, catalog, mcpOrchestration, null,
                    mcpCatalog, mock(RepositoryApiClient.class), allowed, null);
        }

        private static ToolCallContext ctx(String tool, List<String> args) {
            return new ToolCallContext(null, null, null, Workspace.unmanaged(Path.of("/tmp/ws")),
                    ImplementationPlan.ToolRequest.builder().id("id-1").tool(tool).args(args).build());
        }

        private static String eqStr(String expected) {
            return ArgumentMatchers.argThat(expected::equals);
        }

        @SafeVarargs
        private static <T> List<T> eqArgs(T... expected) {
            List<T> exp = List.of(expected);
            return ArgumentMatchers.argThat(actual -> actual != null && actual.equals(exp));
        }
    }

    /**
     * The writer's {@code get-issue} and {@code search-issues} tools: the curated issue JSON the
     * agent sees, the same shape for every provider.
     */
    @Nested
    class IssueTools {

        private final RepositoryApiClient repositoryClient = mock(RepositoryApiClient.class);
        private final AgentToolRouter router = new AgentToolRouter(mock(ToolExecutionService.class),
                new ToolCatalog(new AgentConfigProperties()), null, null, McpToolCatalog.empty(),
                repositoryClient, Set.of("get-issue", "search-issues"), null);

        @Test
        void getIssueReturnsTheCuratedIssue() {
            when(repositoryClient.getIssueDetails("o", "r", 12L)).thenReturn(Optional.of(new IssueDetails(
                    12L, "Crash", "Steps", "open", "https://host/o/r/issues/12",
                    new IssueAuthor("7", "alice", "Alice A."))));

            ToolResult res = router.execute(AgentToolRouter.Mode.WRITER, ctx("get-issue", List.of("12")));

            assertThat(res.success()).isTrue();
            assertThat(node(res.output())).isEqualTo(node("""
                    {"number":12,"title":"Crash","body":"Steps","state":"open",
                     "url":"https://host/o/r/issues/12","author":"alice"}"""));
        }

        @Test
        void getIssueLeavesOutFieldsTheProviderDidNotReport() {
            when(repositoryClient.getIssueDetails("o", "r", 12L)).thenReturn(Optional.of(new IssueDetails(
                    12L, "Crash", null, null, null, null)));

            ToolResult res = router.execute(AgentToolRouter.Mode.WRITER, ctx("get-issue", List.of("12")));

            assertThat(node(res.output())).isEqualTo(node("""
                    {"number":12,"title":"Crash"}"""));
        }

        @Test
        void getIssueDefaultsToTheIssueTheAgentWorksOn() {
            when(repositoryClient.getIssueDetails("o", "r", 42L)).thenReturn(Optional.of(new IssueDetails(
                    42L, "Current", null, null, null, null)));

            ToolResult res = router.execute(AgentToolRouter.Mode.WRITER, ctx("get-issue", List.of()));

            assertThat(node(res.output()).get("title").asString()).isEqualTo("Current");
        }

        @Test
        void getIssueReturnsAnEmptyObjectWhenTheProviderHasNoIssueLookup() {
            when(repositoryClient.getIssueDetails("o", "r", 12L)).thenReturn(Optional.empty());

            ToolResult res = router.execute(AgentToolRouter.Mode.WRITER, ctx("get-issue", List.of("12")));

            assertThat(res.success()).isTrue();
            assertThat(res.output()).isEqualTo("{}");
        }

        @Test
        void searchIssuesReturnsAtMostTenCuratedIssues() {
            List<IssueDetails> hits = new ArrayList<>();
            for (long i = 1; i <= 12; i++) {
                hits.add(new IssueDetails(i, "Issue " + i, null, "open", null, new IssueAuthor("7", "alice", null)));
            }
            when(repositoryClient.searchIssues("o", "r", "crash")).thenReturn(hits);

            ToolResult res = router.execute(AgentToolRouter.Mode.WRITER, ctx("search-issues", List.of("crash")));

            JsonNode issues = node(res.output());
            assertThat(issues.size()).isEqualTo(10);
            assertThat(issues.get(0)).isEqualTo(node("""
                    {"number":1,"title":"Issue 1","state":"open","author":"alice"}"""));
            assertThat(issues.get(9).get("number").asLong()).isEqualTo(10L);
        }

        private static ToolCallContext ctx(String tool, List<String> args) {
            return new ToolCallContext("o", "r", 42L, Workspace.unmanaged(Path.of("/tmp/ws")),
                    ImplementationPlan.ToolRequest.builder().id("id-1").tool(tool).args(args).build());
        }
    }

    /** {@link AgentToolRouter#prDiff}: which hunks a {@code pr-diff} call shows, and how. */
    @Nested
    class PrDiff {

        private static String fileDiff(String path, String line) {
            return "diff --git a/" + path + " b/" + path + "\n"
                    + "index 1111111..2222222 100644\n"
                    + "--- a/" + path + "\n"
                    + "+++ b/" + path + "\n"
                    + "@@ -1,1 +1,1 @@\n"
                    + "-old\n"
                    + "+" + line + "\n";
        }

        private static final DiffSummary SUMMARY = DiffSummary.parse(
                fileDiff("src/A.java", "alpha") + fileDiff("src/B.java", "beta"));

        @Test
        void oneFileKeepsTheOutputWithoutAHeading() {
            ToolResult result = AgentToolRouter.prDiff(SUMMARY, List.of("src/A.java"));

            assertThat(result.success()).isTrue();
            assertThat(result.output()).doesNotContain("### ").contains("+alpha").doesNotContain("beta");
        }

        @Test
        void severalFilesComeTogetherEachUnderItsPath() {
            ToolResult result = AgentToolRouter.prDiff(SUMMARY, List.of("src/A.java", "src/B.java", "src/A.java"));

            assertThat(result.output()).startsWith("### src/A.java\n")
                    .contains("+alpha", "\n\n### src/B.java\n", "+beta");
            assertThat(result.output().indexOf("### src/A.java")).isEqualTo(result.output().lastIndexOf("### src/A.java"));
        }

        @Test
        void aPathWithoutHunksIsNamedFirstAndTheOthersAreStillShown() {
            ToolResult some = AgentToolRouter.prDiff(SUMMARY, List.of("src/A.java", "src/Gone.java"));
            ToolResult none = AgentToolRouter.prDiff(SUMMARY, List.of("src/Gone.java"));

            assertThat(some.output()).startsWith("No diff hunks found for: src/Gone.java\n\n### src/A.java\n")
                    .doesNotContain("Changed files:");
            assertThat(none.output()).isEqualTo("No diff hunks found for: src/Gone.java\n"
                    + "Changed files: src/A.java, src/B.java");
        }

        @Test
        void morePathsThanTheCapAreNamedAsNotShown() {
            List<String> paths = new ArrayList<>(List.of("src/A.java"));
            for (int i = 0; i < AgentToolRouter.MAX_PR_DIFF_FILES; i++) {
                paths.add("src/X" + i + ".java");
            }

            ToolResult result = AgentToolRouter.prDiff(SUMMARY, paths);

            assertThat(result.output()).contains("Not shown, call pr-diff again for: src/X7.java "
                    + "(at most 8 files and about 40000 characters per call)\n", "+alpha");
        }

        @Test
        void filesOverTheCharacterCapGoToAnotherCallButTheFirstIsAlwaysShown() {
            int big = AgentToolRouter.MAX_PR_DIFF_CHARS * 3 / 4;
            DiffSummary summary = DiffSummary.parse(fileDiff("src/Big.java", "x".repeat(big))
                    + fileDiff("src/Huge.java", "y".repeat(AgentToolRouter.MAX_PR_DIFF_CHARS * 2))
                    + fileDiff("src/Small.java", "small"));

            ToolResult result = AgentToolRouter.prDiff(summary, List.of("src/Big.java", "src/Huge.java", "src/Small.java"));
            ToolResult alone = AgentToolRouter.prDiff(summary, List.of("src/Huge.java"));

            assertThat(result.output()).startsWith("Not shown, call pr-diff again for: src/Huge.java (")
                    .contains("### src/Big.java\n", "### src/Small.java\n", "+small")
                    .doesNotContain("yyyy");
            assertThat(alone.output()).contains("y".repeat(AgentToolRouter.MAX_PR_DIFF_CHARS * 2));
        }

        @Test
        void trailingSpacesOfTheLastLineAreKept() {
            // the last line of the hunk ends in a Markdown hard break (two spaces)
            DiffSummary summary = DiffSummary.parse(fileDiff("doc/A.md", "line with a break  "));

            ToolResult one = AgentToolRouter.prDiff(summary, List.of("doc/A.md"));
            ToolResult two = AgentToolRouter.prDiff(summary, List.of("doc/A.md", "src/A.java"));

            assertThat(one.output()).endsWith("+line with a break  ");
            // the file is still the last block when the other path has no hunks
            assertThat(two.output()).startsWith("No diff hunks found for: src/A.java\n").endsWith("+line with a break  ");
            assertThat(AgentToolRouter.withoutTrailingNewlines("a  \n\r\n")).isEqualTo("a  ");
        }

        @Test
        void noPathIsAnError() {
            ToolResult result = AgentToolRouter.prDiff(SUMMARY, List.of(" ", ""));

            assertThat(result.success()).isFalse();
            assertThat(result.error()).isEqualTo("pr-diff requires a file path argument");
        }

        @Test
        void theArrayOfANativeCallBecomesThePathList() {
            var schema = new ToolCatalog(new AgentConfigProperties()).schemaOf("pr-diff").orElseThrow();
            var call = AgentJackson.mapper().readTree("{\"paths\": [\"src/A.java\", \"src/B.java\"]}");

            assertThat(ToolArguments.toPositional("pr-diff", call, schema)).containsExactly("src/A.java", "src/B.java");
        }
    }

    /**
     * The nested half of the router: what a sandboxed program's tool call does.
     *
     * <p>The point of these tests is that a program gets no second dispatch path. A nested call goes
     * through {@code execute} like any other, so the whitelist gates it, the arguments arrive flattened
     * where the executors expect them, and {@code execute-code} itself is out of reach — a program
     * cannot nest sandboxes.</p>
     *
     * <p>{@code execute-code} has to be on the whitelist in these tests, exactly as it does in
     * production: the whitelist is checked before anything else, so a bot that has not selected the
     * tool cannot reach the sandbox at all.</p>
     */
    @Nested
    class ExecuteCode {

        private static ProcessPythonExecutionService optedInSandbox() {
            AgentConfigProperties config = new AgentConfigProperties();
            return new ProcessPythonExecutionService(config);
        }

        /** A stand-in for the sandbox: it makes one nested call and hands the answer straight back. */
        private static final class Program implements PythonExecutionService {

            private final String tool;
            private final String arguments;
            private ToolResult nested;
            private List<ToolDescriptor> advertised;

            Program(String tool, String arguments) {
                this.tool = tool;
                this.arguments = arguments;
            }

            @Override
            public PythonExecutionOutcome execute(String code, CodeExecutionScope scope) {
                this.advertised = scope.available();
                this.nested = scope.executor().call(tool, node(arguments));
                return new PythonExecutionOutcome(nested.success(), nested.exitCode(), nested.output(),
                        nested.error());
            }
        }

        private static ToolCallContext context(Path workspace, String... args) {
            return new ToolCallContext("owner", "repo", 1L, Workspace.unmanaged(workspace),
                    ImplementationPlan.ToolRequest.builder()
                            .id("tool-1")
                            .tool("execute-code")
                            .args(List.of(args))
                            .build(),
                    null);
        }

        private static AgentToolRouter router(ToolExecutionService tools, Set<String> allowed,
                                             PythonExecutionService sandbox) {
            return new AgentToolRouter(tools, new ToolCatalog(CONFIG), mock(McpOrchestrationService.class),
                    null, McpToolCatalog.empty(), mock(RepositoryApiClient.class), allowed, sandbox);
        }

        private static Set<String> botWithExecuteCode() {
            return Set.of("execute-code", "cat");
        }

        @Test
        void aProgramsToolCallReachesTheSurfaceDispatch() throws IOException {
            Path workspace = Files.createTempDirectory("router-nested");
            Files.writeString(workspace.resolve("Main.java"), "class Main {}\n");
            ToolExecutionService tools =
                    ToolExecutionServices.create(CONFIG);
            Program program = new Program("cat", "{\"path\": \"Main.java\"}");

            ToolResult result = router(tools, botWithExecuteCode(), program)
                    .execute(AgentToolRouter.Mode.CODING, context(workspace, "print(1)"));

            // The file's contents came back, so cat received the path flattened out of the JSON.
            assertThat(result.success()).isTrue();
            assertThat(result.output()).contains("class Main {}");
            // What the program sees is what the model would have seen.
            assertThat(program.nested.output()).contains("class Main {}");
        }

        @Test
        void aProgramSeesTheSurfaceAdvertisedTools() throws IOException {
            Path workspace = Files.createTempDirectory("router-advert");
            Program program = new Program("cat", "{\"path\": \"Main.java\"}");

            router(mock(ToolExecutionService.class), botWithExecuteCode(), program)
                    .execute(AgentToolRouter.Mode.CODING, context(workspace, "print(1)"));

            assertThat(program.advertised).extracting("name").contains("cat");
        }

        @Test
        void aProgramCannotNestSandboxes() throws IOException {
            Path workspace = Files.createTempDirectory("router-recursion");
            ToolExecutionService tools = mock(ToolExecutionService.class);
            Program program = new Program("execute-code", "{\"code\": \"print(2)\"}");

            router(tools, botWithExecuteCode(), program)
                    .execute(AgentToolRouter.Mode.CODING, context(workspace, "print(1)"));

            assertThat(program.nested.success()).isFalse();
            assertThat(program.nested.error()).contains("cannot be called from a program");
            verifyNoInteractions(tools);
        }

        @Test
        void aProgramCannotTransferFiles() throws IOException {
            Path workspace = Files.createTempDirectory("router-transfer");
            ToolExecutionService tools = mock(ToolExecutionService.class);
            Program program = new Program("upload-file", "{\"path\": \"a.png\", \"url\": \"https://h/u\"}");

            router(tools, Set.of("execute-code", "upload-file", "download-file", "file-info"), program)
                    .execute(AgentToolRouter.Mode.CODING, context(workspace, "print(1)"));

            assertThat(program.nested.error()).contains("cannot be called from a program");
            assertThat(program.advertised).extracting("name")
                    .contains("file-info").doesNotContain("upload-file", "download-file");
            verifyNoInteractions(tools);
        }

        @Test
        void theBotWhitelistGatesProgramsToo() throws IOException {
            Path workspace = Files.createTempDirectory("router-whitelist");
            ToolExecutionService tools = mock(ToolExecutionService.class);
            Program program = new Program("rg", "{\"pattern\": \"Main\"}");

            router(tools, botWithExecuteCode(), program)
                    .execute(AgentToolRouter.Mode.CODING, context(workspace, "print(1)"));

            assertThat(program.nested.success()).isFalse();
            verifyNoInteractions(tools);
        }

        @Test
        void aDeploymentWithoutASandboxSaysSo() throws IOException {
            ToolResult result = router(mock(ToolExecutionService.class), botWithExecuteCode(), null)
                    .execute(AgentToolRouter.Mode.CODING,
                            context(Files.createTempDirectory("router-nosandbox"), "print(1)"));

            assertThat(result.success()).isFalse();
            assertThat(result.error()).contains("not available in this deployment");
        }

        @Test
        void theProgramIsTheFirstArgument() throws IOException {
            ToolResult result = router(mock(ToolExecutionService.class), botWithExecuteCode(),
                    new Program("cat", "{\"path\": \"Main.java\"}"))
                    .execute(AgentToolRouter.Mode.CODING,
                            context(Files.createTempDirectory("router-noarg")));

            assertThat(result.success()).isFalse();
            assertThat(result.error()).contains("\"code\"");
        }

        /**
         * A model call that names the wrong property ({@code program} instead of {@code code}) must be
         * refused, not run. The mapping leaves no argument for a declared tool whose shape it does not
         * recognise — the raw object used to fall through and evaluate as a silent, successful no-op.
         */
        @Test
        void aCallThatNamesTheWrongPropertyIsRefusedInsteadOfRun() throws IOException {
            ToolCatalog catalog = new ToolCatalog(CONFIG);
            ToolCallContext context = new ToolCallContext("owner", "repo", 1L,
                    Workspace.unmanaged(Files.createTempDirectory("router-wrong-arg")),
                    ImplementationPlan.ToolRequest.builder()
                            .id("tool-1")
                            .tool("execute-code")
                            .args(ToolArguments.toPositional("execute-code",
                                    node("{\"program\": \"print('should not run')\"}"),
                                    catalog.schemaOf("execute-code").orElse(null)))
                            .build(),
                    null);

            ToolResult result = router(mock(ToolExecutionService.class), botWithExecuteCode(),
                    optedInSandbox())
                    .execute(AgentToolRouter.Mode.CODING, context);

            assertThat(result.success()).isFalse();
            assertThat(result.output()).isEmpty();
            assertThat(result.error()).contains("\"code\"");
        }

        @Test
        void aBotWithoutTheToolNeverReachesTheSandbox() throws IOException {
            Program program = new Program("cat", "{\"path\": \"Main.java\"}");

            ToolResult result = router(mock(ToolExecutionService.class), Set.of("cat"), program)
                    .execute(AgentToolRouter.Mode.CODING,
                            context(Files.createTempDirectory("router-unselected"), "print(1)"));

            assertThat(result.success()).isFalse();
            assertThat(program.advertised).isNull();
        }

        @Test
        void aRealProgramRunsThroughTheDispatchAndPrintsItsNestedCall() throws IOException {
            assumePython3();
            Path workspace = Files.createTempDirectory("router-real-python");
            Files.writeString(workspace.resolve("Main.java"), "class Main {}\n");
            ToolExecutionService tools =
                    ToolExecutionServices.create(CONFIG);
            String program = """
                    import ai_git_bot

                    result = ai_git_bot.tools.call("cat", {"path": "Main.java"})
                    print(result["output"])
                    """;

            ToolResult result = router(tools, botWithExecuteCode(),
                    optedInSandbox())
                    .execute(AgentToolRouter.Mode.CODING, context(workspace, program));

            // The file's text made it: python -> bridge -> router -> the real cat -> back out of stdout.
            assertThat(result.success()).isTrue();
            assertThat(result.output()).contains("class Main {}");
        }

        /**
         * A program submitted the way the model submits it, with nothing stubbed between the argument
         * object and the interpreter. That is the seam the bug lived in: every other test in this class
         * hands the program over positionally, so the raw-JSON fallback passed for a program that had
         * chosen to print nothing.
         */
        @Test
        void aProgramSubmittedAsTheModelSubmitsItPrintsItsOutput() throws IOException {
            assumePython3();
            Path workspace = Files.createTempDirectory("router-model-args");
            ToolCatalog catalog = new ToolCatalog(CONFIG);
            ToolCallContext context = new ToolCallContext("owner", "repo", 1L, Workspace.unmanaged(workspace),
                    ImplementationPlan.ToolRequest.builder()
                            .id("tool-1")
                            .tool("execute-code")
                            .args(ToolArguments.toPositional("execute-code",
                                    node("{\"code\": \"print('CHARS', 11)\"}"),
                                    catalog.schemaOf("execute-code").orElse(null)))
                            .build(),
                    null);

            ToolResult result = router(mock(ToolExecutionService.class), botWithExecuteCode(),
                    optedInSandbox())
                    .execute(AgentToolRouter.Mode.CODING, context);

            assertThat(result.success()).isTrue();
            assertThat(result.output()).contains("CHARS 11");
        }

        /**
         * The shape that produced an empty result in the field: read a repository file, print a couple of
         * statistics about it. The checkout is not on the program's filesystem — the sandbox has its own
         * empty working directory — so the file is read through the tool surface like everything else.
         */
        @Test
        void aProgramReadsARepositoryFileThroughTheToolsAndPrintsItsStatistics() throws IOException {
            assumePython3();
            Path workspace = Files.createTempDirectory("router-repo-stats");
            Files.writeString(workspace.resolve("SWREQ.md"), "one\ntwo\nthree\n");
            ToolExecutionService tools =
                    ToolExecutionServices.create(CONFIG);
            String program = """
                    import ai_git_bot

                    data = ai_git_bot.tools.call("cat", {"path": "SWREQ.md"})["output"]
                    print("CHARS", len(data))
                    print("LINES", data.count(chr(10)))
                    """;

            ToolResult result = router(tools, botWithExecuteCode(),
                    optedInSandbox())
                    .execute(AgentToolRouter.Mode.CODING, context(workspace, program));

            assertThat(result.success()).isTrue();
            assertThat(result.output()).contains("CHARS ").contains("LINES ");
        }

        /**
         * The sweep the field report was attempting — glob a set of files, read each one, print a summary
         * — done the way the sandbox supports it: {@code find} lists, {@code cat} reads, both over the
         * bridge. {@code open()} is not an option, because the program has no checkout of its own; this
         * pins the recipe in the tool description as one that actually works.
         */
        @Test
        void aProgramSweepsTheCheckoutThroughTheToolSurface() throws IOException {
            assumePython3();
            Path workspace = Files.createTempDirectory("router-sweep");
            Files.createDirectories(workspace.resolve("items"));
            Files.writeString(workspace.resolve("items/mdeg_110100-11_SWREQ_1.md"), "# One\nalpha\nbravo\n");
            Files.writeString(workspace.resolve("items/mdeg_110100-11_SWREQ_2.md"), "# Two\ncharlie\n");
            ToolExecutionService tools =
                    ToolExecutionServices.create(CONFIG);
            // `tools` bare, no import: that is the form the tool description gives the model.
            String program = """
                    found = tools.call("find", {"args": ["items/mdeg_*_SWREQ_*.md"]})["output"]
                    paths = [line.strip() for line in found.splitlines() if line.strip()]
                    print("item files:", len(paths))
                    for path in paths:
                        data = tools.call("cat", {"path": path})["output"]
                        print(path, "lines:", data.count(chr(10)))
                    """;

            ToolResult result = router(tools, Set.of("execute-code", "find", "cat"),
                    optedInSandbox())
                    .execute(AgentToolRouter.Mode.CODING, context(workspace, program));

            assertThat(result.success()).isTrue();
            assertThat(result.output())
                    .contains("item files: 2")
                    .contains("mdeg_110100-11_SWREQ_1.md");
        }

        /**
         * A program reads repository state and nothing else. Writes, the branch switch and the build tools
         * stay model calls: the strategy classifies a round by the tools the model asked for, so a
         * mutation hidden inside a program would be booked as a read-only round.
         */
        @Test
        void aProgramCannotMutateTheWorkspaceThroughTheToolSurface() throws IOException {
            assumePython3();
            Path workspace = Files.createTempDirectory("router-nested-write");
            Files.writeString(workspace.resolve("README.md"), "readable\n");
            ToolExecutionService tools =
                    ToolExecutionServices.create(CONFIG);
            String program = """
                    written = tools.call("write-file", {"path": "generated.txt", "content": "x"})
                    print("write success:", written["success"])
                    switched = tools.call("branch-switcher", {"branch": "release"})
                    print("branch success:", switched["success"])
                    read = tools.call("cat", {"path": "README.md"})
                    print("read success:", read["success"], "|", read["output"].strip())
                    """;

            ToolResult result = router(tools, Set.of("execute-code", "write-file", "branch-switcher", "cat"),
                    optedInSandbox()).execute(AgentToolRouter.Mode.CODING, context(workspace, program));

            assertThat(result.success()).isTrue();
            assertThat(result.output())
                    .contains("write success: False")
                    .contains("branch success: False")
                    .contains("read success: True | 1 | readable");
            assertThat(Files.exists(workspace.resolve("generated.txt")))
                    .as("a program cannot write through the tool surface")
                    .isFalse();
        }
    }

    /** How {@code execute-code} output keeps and reports its truncation, end to end through a real interpreter. */
    @Nested
    class ExecuteCodeTruncation {

        @TempDir
        Path workspace;

        @Test
        void executeCodeRetainsByteTruncationAfterUtf8BoundaryTrimming() {
            assumePython3();
            AgentConfigProperties config = new AgentConfigProperties();
            config.getBudget().setMaxToolResultChars(8_000);

            ToolResult result = executeCode(config, "print('x' + chr(0x4e00) * 4000, end='')");

            assertThat(result.success()).isTrue();
            assertThat(result.output()).startsWith("x一");
            assertThat(result.output().contains("[output truncated at 9024 bytes]"))
                    .as("byte truncation remains visible after UTF-8 boundary trimming").isTrue();
            assertThat(result.outputTruncated()).isTrue();
            assertThat(result.formatForAi()).contains("not complete evidence");
        }

        @Test
        void executeCodeDoesNotMarkExactByteLimitOutputAsTruncated() {
            assumePython3();
            AgentConfigProperties config = new AgentConfigProperties();
            config.getBudget().setMaxToolResultChars(8_000);

            ToolResult result = executeCode(config, "print(chr(0x4e00) * 3008, end='')");

            assertThat(result.success()).isTrue();
            assertThat(result.output()).isEqualTo("一".repeat(3008));
            assertThat(result.outputTruncated()).isFalse();
            assertThat(result.formatForAi()).doesNotContain("not complete evidence");
        }

        @ParameterizedTest
        @ValueSource(booleans = {false, true})
        void executeCodePreservesCharacterTruncationOnBothSuccessAndFailure(boolean failed) {
            assumePython3();
            AgentConfigProperties config = new AgentConfigProperties();
            config.getBudget().setMaxToolResultChars(8_000);

            ToolResult result = executeCode(config,
                    "print('x' * 12000, end='')" + (failed ? "; raise SystemExit(7)" : ""));

            assertThat(result.success()).isEqualTo(!failed);
            assertThat(result.exitCode()).isEqualTo(failed ? 7 : 0);
            assertThat(result.output()).contains("[output truncated at 8000 chars]");
            assertThat(result.outputTruncated()).isTrue();
            assertThat(result.formatForAi()).contains("not complete evidence");
        }

        @Test
        void aRealProgramSeesTheNestedLocalTruncationFlagAndWarning() throws Exception {
            assumePython3();
            Files.writeString(workspace.resolve("Large.txt"), "x".repeat(11_000));
            AgentConfigProperties config = new AgentConfigProperties();
            config.getBudget().setMaxToolResultChars(20_000);

            ToolResult result = executeCode(config, """
                    result = tools.call("cat", {"path": "Large.txt"})
                    print("truncated", result["outputTruncated"])
                    print(result["output"])
                    """);

            assertThat(result.success()).isTrue();
            assertThat(result.output()).contains("truncated True", "not complete evidence");
            assertThat(result.outputTruncated()).isFalse();
        }

        private ToolResult executeCode(AgentConfigProperties config, String code) {
            ToolCatalog catalog = new ToolCatalog(config);
            ToolExecutionService tools = ToolExecutionServices.create(config, catalog);
            AgentToolRouter router = new AgentToolRouter(tools, catalog, null, null, McpToolCatalog.empty(),
                    null, Set.of("execute-code", "cat"), new ProcessPythonExecutionService(config));
            ToolCallContext context = new ToolCallContext("owner", "repo", 1L, Workspace.unmanaged(workspace),
                    ImplementationPlan.ToolRequest.builder().id("run-1").tool("execute-code")
                            .args(List.of(code)).build(), null);
            return router.execute(AgentToolRouter.Mode.CODING, context);
        }
    }
}
