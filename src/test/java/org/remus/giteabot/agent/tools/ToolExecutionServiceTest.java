package org.remus.giteabot.agent.tools;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.remus.giteabot.agent.tools.builtin.WorkspaceTool;
import org.remus.giteabot.agent.tools.builtin.validation.PathBinaryTool;
import org.remus.giteabot.agent.tools.model.ToolResult;
import org.remus.giteabot.agent.validation.PathRejectedException;
import org.remus.giteabot.agent.validation.Workspace;
import org.remus.giteabot.config.AgentConfigProperties;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The service only routes: a call that the catalog allows for the family reaches the tool registered
 * under its name, anything else is refused before a tool runs; what a tool lets propagate becomes a
 * failed result. What the tools do is tested in
 * their own classes under {@code org.remus.giteabot.agent.tools.builtin}; {@link ProductionWiring}
 * checks the component-scanned registry.
 */
class ToolExecutionServiceTest {

    private static final Workspace WORKSPACE = Workspace.unmanaged(Path.of("/workspace"));

    private final AgentConfigProperties config = new AgentConfigProperties();
    private final PathBinaryTool pathBinaryTool = mock(PathBinaryTool.class);

    private final RecordingTool cat = new RecordingTool("cat");
    private final RecordingTool search = new RecordingTool("rg", "ripgrep", "grep");
    private final RecordingTool writeFile = new RecordingTool("write-file");
    private final RecordingTool npm = new RecordingTool("npm");
    private final RecordingTool execute = new RecordingTool("execute");

    private ToolExecutionService service(WorkspaceTool... tools) {
        return new ToolExecutionService(new ToolCatalog(config), List.of(tools), pathBinaryTool);
    }

    private ToolExecutionService service() {
        return service(cat, search, writeFile, npm, execute);
    }

    // ---- context ----------------------------------------------------------

    @Test
    void contextCall_reachesTheContextToolWithItsArgumentsAndReturnsItsResult() {
        ToolResult result = service().executeContextTool(WORKSPACE, "cat", List.of("App.java", "1", "5"));

        assertThat(result).isSameAs(cat.result);
        assertThat(cat.calls).containsExactly(List.of("App.java", "1", "5"));
        assertThat(cat.workspaces).containsExactly(WORKSPACE);
        assertThat(search.calls).isEmpty();
    }

    @Test
    void contextCall_nameIsStrippedAndLowercased() {
        service().executeContextTool(WORKSPACE, "  CAT ", List.of("App.java"));

        assertThat(cat.calls).hasSize(1);
    }

    @Test
    void contextCall_everyNameOfAToolReachesIt() {
        ToolExecutionService service = service();

        service.executeContextTool(WORKSPACE, "rg", List.of("a"));
        service.executeContextTool(WORKSPACE, "ripgrep", List.of("b"));
        service.executeContextTool(WORKSPACE, "grep", List.of("c"));

        assertThat(search.calls).containsExactly(List.of("a"), List.of("b"), List.of("c"));
    }

    @Test
    void contextCall_nameOutsideTheCatalogIsRefused() {
        ToolResult result = service().executeContextTool(WORKSPACE, "rm", List.of("-rf", "."));

        assertThat(result.success()).isFalse();
        assertThat(result.error()).startsWith("Repository tool 'rm' is not available. Available tools: [")
                .contains("cat");
    }

    @Test
    void contextCall_aFileToolIsRefused() {
        ToolResult result = service().executeContextTool(WORKSPACE, "write-file", List.of("a", "b"));

        assertThat(result.error()).startsWith("Repository tool 'write-file' is not available.");
        assertThat(writeFile.calls).isEmpty();
    }

    @Test
    void contextCall_catalogNameWithoutComponentIsNotImplemented() {
        // the catalog lists tree, but this registry has no tree component
        ToolResult result = service().executeContextTool(WORKSPACE, "tree", List.of());

        assertThat(result.success()).isFalse();
        assertThat(result.error()).isEqualTo("Repository tool 'tree' is not implemented");
    }

    // ---- file -------------------------------------------------------------

    @Test
    void fileCall_reachesTheFileTool() {
        ToolResult result = service().executeFileTool(WORKSPACE, " Write-File", List.of("a.txt", "x"));

        assertThat(result).isSameAs(writeFile.result);
        assertThat(writeFile.calls).containsExactly(List.of("a.txt", "x"));
    }

    @Test
    void fileCall_aContextToolIsRefused() {
        ToolResult result = service().executeFileTool(WORKSPACE, "cat", List.of("a.txt"));

        assertThat(result.success()).isFalse();
        assertThat(result.error()).startsWith("File tool 'cat' is not available. Available tools: [")
                .contains("write-file");
        assertThat(cat.calls).isEmpty();
    }

    @Test
    void fileCall_catalogNameWithoutComponentIsNotImplemented() {
        ToolResult result = service().executeFileTool(WORKSPACE, "mkdir", List.of("dir"));

        assertThat(result.error()).isEqualTo("File tool 'mkdir' is not implemented");
    }

    // ---- validation -------------------------------------------------------

    @Test
    void validationCall_aDedicatedComponentHandlesItsName() {
        ToolResult result = service().executeTool(WORKSPACE, "npm", List.of("test"));

        assertThat(result).isSameAs(npm.result);
        assertThat(npm.calls).containsExactly(List.of("test"));
        verify(pathBinaryTool, never()).execute(any(), anyString(), anyList());
    }

    @Test
    void validationCall_aConfiguredNameWithoutComponentRunsFromPath() {
        ToolResult fromPath = new ToolResult(true, 0, "BUILD SUCCESS", "");
        when(pathBinaryTool.execute(WORKSPACE, "mvn", List.of("verify"))).thenReturn(fromPath);

        ToolResult result = service().executeTool(WORKSPACE, "mvn", List.of("verify"));

        assertThat(result).isSameAs(fromPath);
        assertThat(npm.calls).isEmpty();
    }

    @Test
    void validationCall_moonPassesCiArgumentsToTheConfiguredBinary() {
        ToolResult fromPath = new ToolResult(true, 0, "Moon CI passed", "");
        List<String> arguments = List.of("ci", "--base", "HEAD", ":build");
        when(pathBinaryTool.execute(WORKSPACE, "moon", arguments)).thenReturn(fromPath);

        ToolResult result = service().executeTool(WORKSPACE, "moon", arguments);

        assertThat(result).isSameAs(fromPath);
        verify(pathBinaryTool).execute(WORKSPACE, "moon", arguments);
    }

    @Test
    void validationCall_theNameIsMatchedExactly() {
        ToolResult result = service().executeTool(WORKSPACE, "NPM", List.of("test"));

        assertThat(result.success()).isFalse();
        assertThat(result.error()).startsWith("Validation tool 'NPM' is not available. Available tools: [");
        assertThat(npm.calls).isEmpty();
    }

    @Test
    void validationCall_aConfiguredNameTheCatalogKnowsAsAnotherFamilyRunsFromPath() {
        // an operator listing "find" means the binary, not the find context tool
        config.getValidation().setAvailableTools(List.of("find"));
        RecordingTool find = new RecordingTool("find");
        ToolResult fromPath = new ToolResult(true, 0, "./a.txt", "");
        when(pathBinaryTool.execute(WORKSPACE, "find", List.of("."))).thenReturn(fromPath);

        ToolResult result = service(find).executeTool(WORKSPACE, "find", List.of("."));

        assertThat(result).isSameAs(fromPath);
        assertThat(find.calls).isEmpty();
    }

    @Test
    void validationCall_aToolTheOperatorDidNotConfigureIsRefused() {
        config.getValidation().setAvailableTools(List.of("mvn"));
        ToolExecutionService restricted = service();

        ToolResult script = restricted.executeTool(WORKSPACE, "execute", List.of("scripts/validate.sh"));
        ToolResult npmResult = restricted.executeTool(WORKSPACE, "npm", List.of("install"));

        assertThat(script.success()).isFalse();
        assertThat(script.error()).isEqualTo("Validation tool 'execute' is not available. Available tools: [mvn]");
        assertThat(npmResult.error()).isEqualTo("Validation tool 'npm' is not available. Available tools: [mvn]");
        assertThat(execute.calls).isEmpty();
        assertThat(npm.calls).isEmpty();
        verify(pathBinaryTool, never()).execute(any(), anyString(), anyList());
    }

    // ---- failures ---------------------------------------------------------

    @Test
    void aRejectedPathBecomesAFailedResultWithItsOwnMessage() {
        cat.failWith(new PathRejectedException("Path '../x' escapes the workspace via traversal", null));

        ToolResult result = service().executeContextTool(WORKSPACE, "cat", List.of("../x"));

        assertThat(result.success()).isFalse();
        assertThat(result.exitCode()).isEqualTo(-1);
        assertThat(result.error()).isEqualTo("Path '../x' escapes the workspace via traversal");
    }

    @Test
    void anIoFailureBecomesAFailedResultNamedAfterTheTool() {
        writeFile.failWith(new IOException("disk full"));
        npm.failWith(new IOException("no such file"));
        ToolExecutionService service = service();

        ToolResult file = service.executeFileTool(WORKSPACE, "Write-File", List.of("a.txt", "x"));
        ToolResult validation = service.executeTool(WORKSPACE, "npm", List.of("test"));

        assertThat(file.success()).isFalse();
        assertThat(file.error()).isEqualTo("write-file failed: disk full");
        assertThat(validation.error()).isEqualTo("npm failed: no such file");
    }

    // ---- registry ---------------------------------------------------------

    @Test
    void twoToolsClaimingOneName_failTheStart() {
        RecordingTool other = new RecordingTool("cat");

        assertThatThrownBy(() -> service(cat, other))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("'cat' is claimed by both");
    }

    /**
     * The production wiring, with the tools found by component scan: every context and file tool the
     * catalog offers has a component behind it.
     */
    @Nested
    class ProductionWiring {

        /** Catalog CONTEXT names that {@code AgentToolRouter} answers itself, before this service. */
        private static final Set<String> ROUTER_HANDLED = Set.of("pr-diff");

        private final ToolCatalog catalog = new ToolCatalog(config);
        private final ToolExecutionService wired = ToolExecutionServices.create(config, catalog);

        @TempDir
        Path tempDir;

        @Test
        void everyCatalogContextAndFileToolHasAComponent() {
            Workspace workspace = Workspace.unmanaged(tempDir);
            for (String name : catalog.contextToolNames()) {
                if (ROUTER_HANDLED.contains(name)) {
                    continue;
                }
                assertThat(wired.executeContextTool(workspace, name, List.of()).error())
                        .as("context tool %s", name).doesNotContain("not implemented");
            }
            for (String name : catalog.fileToolNames()) {
                assertThat(wired.executeFileTool(workspace, name, List.of()).error())
                        .as("file tool %s", name).doesNotContain("not implemented");
            }
        }
    }

    /** A tool that records its calls and answers with a result of its own, or fails when told to. */
    private static final class RecordingTool implements WorkspaceTool {

        private final Set<String> names;
        private final ToolResult result;
        private final List<List<String>> calls = new ArrayList<>();
        private final List<Workspace> workspaces = new ArrayList<>();
        private IOException failure;

        RecordingTool(String... names) {
            this.names = Set.of(names);
            this.result = new ToolResult(true, 0, "result of " + names[0], "");
        }

        void failWith(IOException failure) {
            this.failure = failure;
        }

        @Override
        public Set<String> names() {
            return names;
        }

        @Override
        public ToolResult execute(Workspace workspace, List<String> arguments) throws IOException {
            workspaces.add(workspace);
            calls.add(arguments);
            if (failure != null) {
                throw failure;
            }
            return result;
        }
    }
}
