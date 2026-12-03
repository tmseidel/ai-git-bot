package org.remus.giteabot.admin;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The top navigation groups the reporting pages (Reviews, Review quality, Security, Workflow runs)
 * in the "Analysis/Reports" dropdown, which carries the one balloon-help step for all of them.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class NavigationMenuTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private AdminService adminService;

    @BeforeEach
    void createAdmin() {
        if (adminService.isSetupRequired()) {
            adminService.createAdmin("admin", "password123");
        }
    }

    @Test
    void reportingPagesAreGroupedInTheAnalysisDropdown() throws Exception {
        String html = render("/workflow-runs");

        String menu = html.substring(html.indexOf("id=\"navAnalysis\""), html.indexOf("</ul>", html.indexOf("id=\"navAnalysis\"")));
        assertThat(menu).contains("Analysis/Reports", "href=\"/reviews\"", "href=\"/review-quality\"",
                "href=\"/security\"", "href=\"/workflow-runs\"");
        // The open page is marked both on the dropdown toggle and on its entry.
        assertThat(html).containsPattern("class=\"nav-link dropdown-toggle active\"[^>]*id=\"navAnalysis\"|"
                + "id=\"navAnalysis\"[^>]*class=\"nav-link dropdown-toggle active\"");
        assertThat(html).containsPattern("class=\"dropdown-item active\" href=\"/workflow-runs\"|"
                + "href=\"/workflow-runs\"\\s+class=\"dropdown-item active\"");
        // One balloon-help step for the group; the hidden dropdown entries carry none.
        assertThat(html).contains("data-tour=\"analysis\"")
                .doesNotContain("data-tour=\"reviews\"", "data-tour=\"reviewQuality\"",
                        "data-tour=\"security\"", "data-tour=\"workflowRuns\"");
    }

    @Test
    void otherPagesLeaveTheAnalysisDropdownInactive() throws Exception {
        String html = render("/dashboard");

        assertThat(html).contains("dropdown-toggle").doesNotContain("dropdown-toggle active", "dropdown-item active");
    }

    private String render(String url) throws Exception {
        return mockMvc.perform(get(url).with(user("admin")))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
    }
}
