package org.remus.giteabot.agent.validation;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.remus.giteabot.agent.tools.ToolCatalog;
import org.remus.giteabot.config.AgentConfigProperties;

import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The production wiring, with the tools found by component scan: every context and file tool the
 * catalog offers has a component behind it. The routing itself is {@link ToolExecutionServiceTest}.
 */
class ToolExecutionServiceWiringTest {

    /** Catalog CONTEXT names that {@code AgentToolRouter} answers itself, before this service. */
    private static final Set<String> ROUTER_HANDLED = Set.of("pr-diff");

    private final AgentConfigProperties config = new AgentConfigProperties();
    private final ToolCatalog catalog = new ToolCatalog(config);
    private final ToolExecutionService service = ToolExecutionServices.create(config, catalog);

    @TempDir
    Path tempDir;

    @Test
    void everyCatalogContextAndFileToolHasAComponent() {
        Workspace workspace = Workspace.unmanaged(tempDir);
        for (String name : catalog.contextToolNames()) {
            if (ROUTER_HANDLED.contains(name)) {
                continue;
            }
            assertThat(service.executeContextTool(workspace, name, List.of()).error())
                    .as("context tool %s", name).doesNotContain("not implemented");
        }
        for (String name : catalog.fileToolNames()) {
            assertThat(service.executeFileTool(workspace, name, List.of()).error())
                    .as("file tool %s", name).doesNotContain("not implemented");
        }
    }
}
