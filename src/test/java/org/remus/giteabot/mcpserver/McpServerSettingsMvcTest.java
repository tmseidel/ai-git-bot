package org.remus.giteabot.mcpserver;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The MCP server block of the General application settings through the real stack: the switch is
 * stored and read back on the next page load, and a token is shown once and identifies the admin
 * who generated it.
 */
@SpringBootTest
@ActiveProfiles("test")
class McpServerSettingsMvcTest {

    private static final String ADMIN = "mcp-settings-admin";

    @Autowired
    private WebApplicationContext context;
    @Autowired
    private McpServerAccessService accessService;

    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
    }

    @AfterEach
    void tearDown() {
        accessService.setEnabled(false, "test");
        accessService.revokeToken(ADMIN);
    }

    @Test
    void theSwitchIsStoredAndShownOnTheNextLoad() throws Exception {
        mvc.perform(post("/system-settings/mcp-server").param("enabled", "true")
                        .with(csrf()).with(user(ADMIN).roles("ADMIN")))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/system-settings#mcp-server"))
                .andExpect(flash().attribute("success", "MCP server enabled"));

        assertThat(accessService.isEnabled()).isTrue();
        mvc.perform(get("/system-settings").with(user(ADMIN).roles("ADMIN")))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("name=\"enabled\" value=\"true\" checked")));

        // An unchecked switch sends no value at all.
        mvc.perform(post("/system-settings/mcp-server").with(csrf()).with(user(ADMIN).roles("ADMIN")))
                .andExpect(flash().attribute("success", "MCP server disabled"));

        assertThat(accessService.isEnabled()).isFalse();
        mvc.perform(get("/system-settings").with(user(ADMIN).roles("ADMIN")))
                .andExpect(content().string(not(containsString("name=\"enabled\" value=\"true\" checked"))));
    }

    @Test
    void aGeneratedTokenIsShownOnceAndIdentifiesTheAdmin() throws Exception {
        MvcResult generated = mvc.perform(post("/system-settings/mcp-server/token")
                        .with(csrf()).with(user(ADMIN).roles("ADMIN")))
                .andExpect(status().is3xxRedirection())
                .andReturn();
        String token = (String) generated.getFlashMap().get("mcpServerNewToken");

        assertThat(token).startsWith(McpServerAccessService.TOKEN_PREFIX);
        assertThat(accessService.ownerOf(token)).contains(ADMIN);
        mvc.perform(get("/system-settings").flashAttr("mcpServerNewToken", token).with(user(ADMIN).roles("ADMIN")))
                .andExpect(content().string(containsString(token)));
        mvc.perform(get("/system-settings").with(user(ADMIN).roles("ADMIN")))
                .andExpect(content().string(not(containsString(token))))
                .andExpect(content().string(containsString("id=\"mcpServerRevokeToken\"")));

        mvc.perform(post("/system-settings/mcp-server/token/revoke").with(csrf()).with(user(ADMIN).roles("ADMIN")))
                .andExpect(flash().attribute("success", "MCP access token revoked"));
        assertThat(accessService.ownerOf(token)).isEmpty();
    }

    @Test
    void theSettingsNeedASignedInAdminAndACsrfToken() throws Exception {
        mvc.perform(post("/system-settings/mcp-server").param("enabled", "true").with(csrf()))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/login"));
        mvc.perform(post("/system-settings/mcp-server").param("enabled", "true").with(user(ADMIN).roles("ADMIN")))
                .andExpect(status().isForbidden());

        assertThat(accessService.isEnabled()).isFalse();
    }
}
