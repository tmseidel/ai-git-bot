package org.remus.giteabot.systemsettings;

import org.junit.jupiter.api.Test;
import org.remus.giteabot.mcp.McpOrchestrationService;
import org.remus.giteabot.mcp.McpToolCatalog;
import org.remus.giteabot.mcp.McpToolDefinition;
import org.remus.giteabot.systemsettings.entity.McpConfiguration;
import org.remus.giteabot.systemsettings.entity.McpSelectedTool;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/**
 * Integration test for {@link McpToolSelectionService#saveSelection} against the real H2
 * schema. Regression test for the unique-constraint violation on uk_mcp_selected_tool that
 * occurred when re-saving a selection still containing already persisted tools: with
 * GenerationType.IDENTITY the inserts from saveAll execute immediately, before the queued
 * deletes, unless the delete is flushed first.
 */
@SpringBootTest
@ActiveProfiles("test")
class McpToolSelectionServiceIntegrationTest {

    @Autowired
    private McpToolSelectionService service;

    @Autowired
    private McpConfigurationRepository mcpConfigurationRepository;

    @Autowired
    private McpSelectedToolRepository mcpSelectedToolRepository;

    @MockitoBean
    private McpOrchestrationService mcpOrchestrationService;

    @Test
    void saveSelection_savingAgainWithOverlappingSelection_persistsWithoutUniqueViolation() {
        McpConfiguration configuration = new McpConfiguration();
        configuration.setName("itest-mcp-tool-selection");
        configuration.setJsonContent("[{\"name\":\"github\",\"url\":\"https://example.test/mcp\"}]");
        mcpConfigurationRepository.save(configuration);
        Long id = configuration.getId();

        when(mcpOrchestrationService.discoverTools(any(McpConfiguration.class))).thenReturn(new McpToolCatalog(List.of(
                new McpToolDefinition("github", "get_commit", "get_commit", "desc", Map.of(), "mcp:github:get_commit"),
                new McpToolDefinition("github", "list_issues", "list_issues", "desc", Map.of(), "mcp:github:list_issues")
        )));

        service.saveSelection(id, List.of("mcp:github:get_commit"));
        // Second save keeps an already persisted tool and adds a new one - this previously
        // failed with a unique constraint violation on uk_mcp_selected_tool.
        service.saveSelection(id, List.of("mcp:github:get_commit", "mcp:github:list_issues"));

        List<McpSelectedTool> persisted = mcpSelectedToolRepository.findByMcpConfigurationId(id);
        assertEquals(2, persisted.size());
        assertTrue(persisted.stream().anyMatch(tool -> tool.getQualifiedName().equals("mcp:github:get_commit")));
        assertTrue(persisted.stream().anyMatch(tool -> tool.getQualifiedName().equals("mcp:github:list_issues")));
    }

    @Autowired
    private McpConfigurationService mcpConfigurationService;

    @Test
    void renamingAConfiguration_keepsItsSelectedTools() {
        McpConfiguration configuration = new McpConfiguration();
        configuration.setName("itest-mcp-rename");
        configuration.setJsonContent("[{\"name\":\"github\",\"url\":\"https://example.test/mcp\"}]");
        Long id = mcpConfigurationService.save(configuration).getId();
        when(mcpOrchestrationService.discoverTools(any(McpConfiguration.class))).thenReturn(new McpToolCatalog(List.of(
                new McpToolDefinition("github", "get_commit", "get_commit", "desc", Map.of(), "mcp:github:get_commit"))));
        service.saveSelection(id, List.of("mcp:github:get_commit"));

        // what the admin form submits: id, new name and JSON, but no tool selection
        McpConfiguration submitted = new McpConfiguration();
        submitted.setId(id);
        submitted.setName("itest-mcp-renamed");
        submitted.setJsonContent("[{\"name\":\"github\",\"url\":\"https://example.test/mcp\"}]");
        mcpConfigurationService.save(submitted);

        assertEquals("itest-mcp-renamed", mcpConfigurationRepository.findById(id).orElseThrow().getName());
        assertEquals(1, mcpSelectedToolRepository.findByMcpConfigurationId(id).size());
    }
}
