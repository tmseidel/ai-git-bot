package org.remus.giteabot.admin;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.remus.giteabot.admin.entity.AiIntegration;
import org.remus.giteabot.admin.entity.Bot;
import org.remus.giteabot.admin.entity.GitIntegration;
import org.remus.giteabot.config.PublicUrl;
import org.remus.giteabot.config.TestMessageSources;
import org.remus.giteabot.prworkflow.config.DeploymentTargetService;
import org.remus.giteabot.prworkflow.config.WorkflowConfigurationService;
import org.remus.giteabot.prworkflow.config.entity.WorkflowConfiguration;
import org.remus.giteabot.prworkflow.config.model.WorkflowConfigurationKind;
import org.remus.giteabot.systemsettings.BotToolConfigurationService;
import org.remus.giteabot.systemsettings.BotToolSelectionService;
import org.remus.giteabot.systemsettings.McpConfigurationService;
import org.remus.giteabot.systemsettings.McpToolSelectionService;
import org.remus.giteabot.systemsettings.SystemPromptService;
import org.remus.giteabot.systemsettings.entity.BotToolConfiguration;
import org.remus.giteabot.systemsettings.entity.McpConfiguration;
import org.remus.giteabot.systemsettings.entity.SystemPrompt;
import org.remus.giteabot.systemsettings.model.BotToolSelectionRow;
import org.remus.giteabot.systemsettings.model.McpToolSelectionRow;
import org.springframework.http.ResponseEntity;
import org.springframework.ui.ExtendedModelMap;
import org.springframework.ui.Model;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;
import org.springframework.web.servlet.mvc.support.RedirectAttributesModelMap;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class BotControllerTest {

    private BotController newController(BotService botService,
                                        McpConfigurationService mcpConfigurationService,
                                        McpToolSelectionService mcpToolSelectionService,
                                        BotToolConfigurationService botToolConfigurationService,
                                        BotToolSelectionService botToolSelectionService) {
        return new BotController(
                botService,
                mock(AiIntegrationService.class),
                mock(GitIntegrationService.class),
                mock(SystemPromptService.class),
                mcpConfigurationService,
                mcpToolSelectionService,
                botToolConfigurationService,
                botToolSelectionService,
                mock(WorkflowConfigurationService.class),
                mock(DeploymentTargetService.class),
                mock(RepositoryPlatformFactory.class), TestMessageSources.messages(), new PublicUrl(""));
    }

    @Test
    void newForm_withoutIntegrations_setsMissingFlags() {
        BotController controller = newController(mock(BotService.class), mock(McpConfigurationService.class),
                mock(McpToolSelectionService.class), mock(BotToolConfigurationService.class),
                mock(BotToolSelectionService.class));
        // Unstubbed Mockito mocks return empty lists for findAll()

        Model model = new ExtendedModelMap();
        String view = controller.newForm(model);

        assertEquals("bots/form", view);
        assertEquals(Boolean.TRUE, model.getAttribute("missingAiIntegration"));
        assertEquals(Boolean.TRUE, model.getAttribute("missingGitIntegration"));
    }

    @Test
    void newForm_withIntegrations_clearsMissingFlags() {
        AiIntegrationService aiIntegrationService = mock(AiIntegrationService.class);
        GitIntegrationService gitIntegrationService = mock(GitIntegrationService.class);
        when(aiIntegrationService.findAll()).thenReturn(List.of(new AiIntegration()));
        GitIntegration git = new GitIntegration();
        git.setId(3L);
        when(gitIntegrationService.findAll()).thenReturn(List.of(git));
        RepositoryPlatformFactory platformFactory = mock(RepositoryPlatformFactory.class);
        when(platformFactory.findCachedUsernames(List.of(git))).thenReturn(Map.of(3L, "ai_bot"));
        BotController controller = new BotController(
                mock(BotService.class),
                aiIntegrationService,
                gitIntegrationService,
                mock(SystemPromptService.class),
                mock(McpConfigurationService.class),
                mock(McpToolSelectionService.class),
                mock(BotToolConfigurationService.class),
                mock(BotToolSelectionService.class),
                mock(WorkflowConfigurationService.class),
                mock(DeploymentTargetService.class),
                platformFactory, TestMessageSources.messages(), new PublicUrl(""));

        Model model = new ExtendedModelMap();
        String view = controller.newForm(model);

        assertEquals("bots/form", view);
        assertEquals(Boolean.FALSE, model.getAttribute("missingAiIntegration"));
        assertEquals(Boolean.FALSE, model.getAttribute("missingGitIntegration"));
        // The dropdown names each integration's account as far as it has been resolved.
        assertEquals(Map.of(3L, "ai_bot"), model.getAttribute("gitUsernames"));
    }

    @Test
    void newForm_exposesIssueWorkflowConfigurations() {
        WorkflowConfigurationService workflowConfigurationService =
                mock(WorkflowConfigurationService.class);
        WorkflowConfiguration issueDefault =
                new WorkflowConfiguration();
        issueDefault.setId(11L);
        issueDefault.setKind(WorkflowConfigurationKind.ISSUE);
        when(workflowConfigurationService.findDefault(
                WorkflowConfigurationKind.ISSUE))
                .thenReturn(Optional.of(issueDefault));
        BotController controller = new BotController(
                mock(BotService.class),
                mock(AiIntegrationService.class),
                mock(GitIntegrationService.class),
                mock(SystemPromptService.class),
                mock(McpConfigurationService.class),
                mock(McpToolSelectionService.class),
                mock(BotToolConfigurationService.class),
                mock(BotToolSelectionService.class),
                workflowConfigurationService,
                mock(DeploymentTargetService.class),
                mock(RepositoryPlatformFactory.class), TestMessageSources.messages(), new PublicUrl(""));

        Model model = new ExtendedModelMap();
        String view = controller.newForm(model);

        assertEquals("bots/form", view);
        // The issue-assigned workflow selector is fed (and pre-selected with
        // the ISSUE default).
        Assertions.assertNotNull(
                model.getAttribute("issueWorkflowConfigurations"));
        Bot formBot = (Bot) model.getAttribute("bot");
        Assertions.assertSame(issueDefault,
                formBot.getIssueWorkflowConfiguration());
    }

    @Test
    void save_bindsIssueWorkflowConfigurationFromRequestParam() {
        BotService botService = mock(BotService.class);
        AiIntegrationService aiIntegrationService = mock(AiIntegrationService.class);
        GitIntegrationService gitIntegrationService = mock(GitIntegrationService.class);
        SystemPromptService systemPromptService = mock(SystemPromptService.class);
        BotToolConfigurationService botToolConfigurationService = mock(BotToolConfigurationService.class);
        WorkflowConfigurationService workflowConfigurationService =
                mock(WorkflowConfigurationService.class);
        when(aiIntegrationService.findById(1L)).thenReturn(Optional.of(new AiIntegration()));
        when(gitIntegrationService.findById(2L)).thenReturn(Optional.of(new GitIntegration()));
        when(systemPromptService.findById(3L))
                .thenReturn(Optional.of(new SystemPrompt()));
        when(botToolConfigurationService.findById(4L))
                .thenReturn(Optional.of(new BotToolConfiguration()));
        WorkflowConfiguration issueConfiguration =
                new WorkflowConfiguration();
        issueConfiguration.setId(9L);
        issueConfiguration.setKind(WorkflowConfigurationKind.ISSUE);
        when(workflowConfigurationService.findById(9L)).thenReturn(Optional.of(issueConfiguration));
        BotController controller = new BotController(
                botService, aiIntegrationService, gitIntegrationService, systemPromptService,
                mock(McpConfigurationService.class), mock(McpToolSelectionService.class),
                botToolConfigurationService, mock(BotToolSelectionService.class),
                workflowConfigurationService,
                mock(DeploymentTargetService.class),
                mock(RepositoryPlatformFactory.class), TestMessageSources.messages(), new PublicUrl(""));

        Bot bot = new Bot();
        String view = controller.save(bot, 1L, 2L, 3L, null, 4L, null, 9L, null, false,
                new ExtendedModelMap(),
                new RedirectAttributesModelMap());

        assertEquals("redirect:/bots", view);
        Assertions.assertSame(issueConfiguration,
                bot.getIssueWorkflowConfiguration());
        Mockito.verify(botService).save(bot, false);
    }

    @Test
    void editForm_existingBot_defaultsMissingFlagsToFalse() {
        BotService botService = mock(BotService.class);
        Bot bot = new Bot();
        bot.setId(1L);
        when(botService.findById(1L)).thenReturn(Optional.of(bot));
        BotController controller = newController(botService, mock(McpConfigurationService.class),
                mock(McpToolSelectionService.class), mock(BotToolConfigurationService.class),
                mock(BotToolSelectionService.class));

        Model model = new ExtendedModelMap();
        String view = controller.editForm(1L, model, mock(RedirectAttributes.class));

        assertEquals("bots/form", view);
        assertEquals(Boolean.FALSE, model.getAttribute("missingAiIntegration"));
        assertEquals(Boolean.FALSE, model.getAttribute("missingGitIntegration"));
    }

    @Test
    void selectedMcpTools_missingConfiguration_returnsNotFound() {
        McpConfigurationService mcpConfigurationService = mock(McpConfigurationService.class);
        McpToolSelectionService mcpToolSelectionService = mock(McpToolSelectionService.class);
        BotController controller = newController(mock(BotService.class), mcpConfigurationService,
                mcpToolSelectionService, mock(BotToolConfigurationService.class), mock(BotToolSelectionService.class));
        when(mcpConfigurationService.findById(55L)).thenReturn(Optional.empty());

        ResponseEntity<List<Map<String, String>>> response = controller.selectedMcpTools(55L);

        assertEquals(404, response.getStatusCode().value());
    }

    @Test
    void selectedMcpTools_existingConfiguration_returnsRows() {
        McpConfigurationService mcpConfigurationService = mock(McpConfigurationService.class);
        McpToolSelectionService mcpToolSelectionService = mock(McpToolSelectionService.class);
        BotController controller = newController(mock(BotService.class), mcpConfigurationService,
                mcpToolSelectionService, mock(BotToolConfigurationService.class), mock(BotToolSelectionService.class));
        McpConfiguration config = new McpConfiguration();
        config.setId(7L);
        when(mcpConfigurationService.findById(7L)).thenReturn(Optional.of(config));
        when(mcpToolSelectionService.loadSelectedTools(7L)).thenReturn(List.of(
                new McpToolSelectionRow("mcp:github:get_file", "github", "get_file", "Get file", "Read file", true)
        ));

        ResponseEntity<List<Map<String, String>>> response = controller.selectedMcpTools(7L);

        assertEquals(200, response.getStatusCode().value());
        assertEquals(1, response.getBody().size());
        assertEquals("mcp:github:get_file", response.getBody().getFirst().get("qualifiedName"));
    }

    @Test
    void selectedBuiltinTools_missingConfiguration_returnsNotFound() {
        BotToolConfigurationService toolConfigurationService = mock(BotToolConfigurationService.class);
        BotToolSelectionService toolSelectionService = mock(BotToolSelectionService.class);
        BotController controller = newController(mock(BotService.class), mock(McpConfigurationService.class),
                mock(McpToolSelectionService.class), toolConfigurationService, toolSelectionService);
        when(toolConfigurationService.findById(99L)).thenReturn(Optional.empty());

        ResponseEntity<List<Map<String, String>>> response = controller.selectedBuiltinTools(99L);

        assertEquals(404, response.getStatusCode().value());
    }

    @Test
    void selectedBuiltinTools_existingConfiguration_returnsRows() {
        BotToolConfigurationService toolConfigurationService = mock(BotToolConfigurationService.class);
        BotToolSelectionService toolSelectionService = mock(BotToolSelectionService.class);
        BotController controller = newController(mock(BotService.class), mock(McpConfigurationService.class),
                mock(McpToolSelectionService.class), toolConfigurationService, toolSelectionService);
        BotToolConfiguration configuration = new BotToolConfiguration();
        configuration.setId(8L);
        when(toolConfigurationService.findById(8L)).thenReturn(Optional.of(configuration));
        when(toolSelectionService.loadSelectedTools(8L)).thenReturn(List.of(
                new BotToolSelectionRow("mvn", "VALIDATION", "Run Maven", true)
        ));

        ResponseEntity<List<Map<String, String>>> response = controller.selectedBuiltinTools(8L);

        assertEquals(200, response.getStatusCode().value());
        assertEquals(1, response.getBody().size());
        assertEquals("mvn", response.getBody().getFirst().get("toolName"));
        assertEquals("VALIDATION", response.getBody().getFirst().get("toolKind"));
    }

    @Test
    void clone_opensTheCopyInEditMode() {
        BotService botService = mock(BotService.class);
        Bot clone = new Bot();
        clone.setId(42L);
        when(botService.cloneBot(7L)).thenReturn(clone);
        BotController controller = newController(botService, mock(McpConfigurationService.class),
                mock(McpToolSelectionService.class), mock(BotToolConfigurationService.class),
                mock(BotToolSelectionService.class));
        RedirectAttributesModelMap redirect = new RedirectAttributesModelMap();

        String view = controller.clone(7L, redirect);

        assertEquals("redirect:/bots/42/edit", view);
        assertEquals("Bot cloned. The copy is disabled and has its own webhook URL: register it with your "
                + "Git provider, then enable the bot.", redirect.getFlashAttributes().get("success"));
    }

    @Test
    void clone_unknownBot_redirectsWithAnError() {
        BotService botService = mock(BotService.class);
        when(botService.cloneBot(7L)).thenThrow(new IllegalArgumentException("Bot not found"));
        BotController controller = newController(botService, mock(McpConfigurationService.class),
                mock(McpToolSelectionService.class), mock(BotToolConfigurationService.class),
                mock(BotToolSelectionService.class));
        RedirectAttributesModelMap redirect = new RedirectAttributesModelMap();

        String view = controller.clone(7L, redirect);

        assertEquals("redirect:/bots", view);
        assertEquals("Bot not found", redirect.getFlashAttributes().get("error"));
    }

    @Test
    void clone_saveFailure_redirectsWithAGenericError() {
        BotService botService = mock(BotService.class);
        when(botService.cloneBot(7L)).thenThrow(new IllegalStateException("SQL: duplicate key bots_name_key"));
        BotController controller = newController(botService, mock(McpConfigurationService.class),
                mock(McpToolSelectionService.class), mock(BotToolConfigurationService.class),
                mock(BotToolSelectionService.class));
        RedirectAttributesModelMap redirect = new RedirectAttributesModelMap();

        String view = controller.clone(7L, redirect);

        assertEquals("redirect:/bots", view);
        assertEquals("Could not create a copy. The application log has the details.",
                redirect.getFlashAttributes().get("error"));
    }
}
