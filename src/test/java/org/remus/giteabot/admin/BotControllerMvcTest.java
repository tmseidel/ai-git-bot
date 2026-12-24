package org.remus.giteabot.admin;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.remus.giteabot.admin.entity.AiIntegration;
import org.remus.giteabot.admin.entity.Bot;
import org.remus.giteabot.admin.entity.GitIntegration;
import org.remus.giteabot.config.PublicUrl;
import org.remus.giteabot.prworkflow.config.DeploymentTargetService;
import org.remus.giteabot.prworkflow.config.WorkflowConfigurationService;
import org.remus.giteabot.systemsettings.BotToolConfigurationService;
import org.remus.giteabot.systemsettings.BotToolSelectionService;
import org.remus.giteabot.systemsettings.McpConfigurationService;
import org.remus.giteabot.systemsettings.McpToolSelectionService;
import org.remus.giteabot.systemsettings.SystemPromptService;
import org.remus.giteabot.systemsettings.entity.BotToolConfiguration;
import org.remus.giteabot.systemsettings.entity.SystemPrompt;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.security.autoconfigure.SecurityAutoConfiguration;
import org.springframework.boot.security.autoconfigure.web.servlet.SecurityFilterAutoConfiguration;
import org.springframework.boot.security.autoconfigure.web.servlet.ServletWebSecurityAutoConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Renders the bot edit form through the real MVC/Thymeleaf stack.
 *
 * <p>Regression guard for the operator-reported 404: the issue-assigned
 * workflow selector's Details button must fetch the ISSUE-kind
 * workflow-configuration endpoint
 * ({@code /system-settings/issue-workflow-configurations/{id}/selected-workflows}).
 * It previously reused the PR-kind base URL, and the PR controller answers
 * 404 for an issue configuration (and for ids that do not exist over there).</p>
 */
@WebMvcTest(BotController.class)
@Import({SecurityConfig.class, PublicUrl.class})
@ImportAutoConfiguration({
        SecurityAutoConfiguration.class,
        ServletWebSecurityAutoConfiguration.class,
        SecurityFilterAutoConfiguration.class
})
@ActiveProfiles("test")
@TestPropertySource(properties = "app.public-url=https://bot.example.com/")
class BotControllerMvcTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private BotService botService;

    @MockitoBean
    private AiIntegrationService aiIntegrationService;

    @MockitoBean
    private GitIntegrationService gitIntegrationService;

    @MockitoBean
    private SystemPromptService systemPromptService;

    @MockitoBean
    private McpConfigurationService mcpConfigurationService;

    @MockitoBean
    private McpToolSelectionService mcpToolSelectionService;

    @MockitoBean
    private BotToolConfigurationService botToolConfigurationService;

    @MockitoBean
    private BotToolSelectionService botToolSelectionService;

    @MockitoBean
    private WorkflowConfigurationService workflowConfigurationService;

    @MockitoBean
    private DeploymentTargetService deploymentTargetService;

    @MockitoBean
    private AdminUserRepository adminUserRepository;

    @MockitoBean
    private RepositoryPlatformFactory repositoryPlatformFactory;

    @Test
    void newForm_issueWorkflowDetailsButtonTargetsTheIssueKindEndpoint() throws Exception {
        mockMvc.perform(get("/bots/new").with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString(
                        "issueWorkflowConfigurationBaseUrl = \"\\/system-settings\\/issue-workflow-configurations\\/\"")))
                .andExpect(content().string(containsString(
                        "fetch(issueWorkflowConfigurationBaseUrl + encodeURIComponent(selectedIssueWorkflowConfigId)"
                                + " + '/selected-workflows')")))
                // the PR selector keeps using the PR-kind endpoint
                .andExpect(content().string(containsString(
                        "fetch(workflowConfigurationBaseUrl + encodeURIComponent(selectedWorkflowConfigId)"
                                + " + '/selected-workflows')")));
    }

    @Test
    void editForm_offersTheSupportedLanguagesAndSelectsTheStoredOne() throws Exception {
        Bot bot = new Bot();
        bot.setId(1L);
        bot.setName("reviewer");
        bot.setLanguage("pl");
        when(botService.findById(1L)).thenReturn(Optional.of(bot));

        String html = mockMvc.perform(get("/bots/1/edit").with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        String select = html.substring(html.indexOf("<select class=\"form-select\" id=\"language\""));
        select = select.substring(0, select.indexOf("</select>"));
        assertThat(select).contains("name=\"language\"")
                .contains("<option value=\"\">Not set</option>")
                .containsPattern("<option value=\"pl\"[^>]*selected[^>]*>Polski</option>")
                .containsPattern("<option value=\"de\"[^>]*>Deutsch</option>")
                .doesNotContainPattern("<option value=\"de\"[^>]*selected");
    }

    @Test
    void save_bindsTheLanguage() throws Exception {
        when(aiIntegrationService.findById(1L)).thenReturn(Optional.of(new AiIntegration()));
        when(gitIntegrationService.findById(2L)).thenReturn(Optional.of(new GitIntegration()));
        when(systemPromptService.findById(3L)).thenReturn(Optional.of(new SystemPrompt()));
        when(botToolConfigurationService.findById(4L)).thenReturn(Optional.of(new BotToolConfiguration()));

        mockMvc.perform(post("/bots/save").with(user("admin").roles("ADMIN")).with(csrf())
                        .param("name", "reviewer").param("language", "pl")
                        .param("aiIntegrationId", "1").param("gitIntegrationId", "2")
                        .param("systemPromptId", "3").param("toolConfigurationId", "4"))
                .andExpect(status().is3xxRedirection());

        ArgumentCaptor<Bot> saved = ArgumentCaptor.forClass(Bot.class);
        verify(botService).save(saved.capture(), eq(false));
        assertThat(saved.getValue().getLanguage()).isEqualTo("pl");
    }

    @Test
    void botPages_showTheFullWebhookUrl() throws Exception {
        AiIntegration ai = new AiIntegration();
        ai.setName("ai");
        GitIntegration git = new GitIntegration();
        git.setId(2L);
        git.setName("git");
        Bot bot = new Bot();
        bot.setId(1L);
        bot.setName("reviewer");
        bot.setWebhookSecret("s3cret");
        bot.setAiIntegration(ai);
        bot.setGitIntegration(git);
        when(botService.findAll()).thenReturn(List.of(bot));
        when(botService.findById(1L)).thenReturn(Optional.of(bot));

        String webhookUrl = "https://bot.example.com/api/webhook/s3cret";
        mockMvc.perform(get("/bots").with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("<code>" + webhookUrl + "</code>")))
                .andExpect(content().string(containsString("data-copy=\"" + webhookUrl + "\"")));
        mockMvc.perform(get("/bots/1/edit").with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("<code>" + webhookUrl + "</code>")));
    }
}
