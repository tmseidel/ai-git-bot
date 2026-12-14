package org.remus.giteabot.agent.issueimpl;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.remus.giteabot.agent.model.ImplementationPlan;
import org.remus.giteabot.agent.tools.ToolCatalog;
import org.remus.giteabot.agent.tools.model.ToolResult;
import org.remus.giteabot.config.AgentConfigProperties;
import org.remus.giteabot.config.BotLanguages;
import org.remus.giteabot.repository.RepositoryApiClient;
import org.remus.giteabot.repository.RepositoryPlatform;
import org.remus.giteabot.repository.TestPlatforms;

import java.util.List;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

/**
 * The coding agent's progress and result comments in a set response language (#689). The
 * English texts are covered by the agent's service tests.
 */
class IssueNotificationServiceTest {

    private RepositoryApiClient client;
    private IssueNotificationService service;

    @BeforeEach
    void setUp() {
        client = mock(RepositoryApiClient.class);
        RepositoryPlatform platform = TestPlatforms.of(client);
        service = new IssueNotificationService(platform, new AiResponseParser(),
                new ToolCatalog(new AgentConfigProperties()), "pl");
    }

    @Test
    void toolPlanComment_usesTheTranslatedHeadingAndBuckets() {
        service.postNativeToolPlanComment("o", "r", 1L, "text", List.of(
                request("c1", "cat", "x"), request("w1", "write-file", "a.txt"), request("m1", "mvn", "verify")));

        verify(client).postIssueComment("o", "r", 1L,
                "🤖 **" + text("notice.codingAgent.responseHeading", "AI Agent") + "**:\n\n"
                        + "text\n\n"
                        + "🔎 **" + text("notice.codingAgent.contextLookups") + "** (1):\n- [c1] `cat x`\n\n"
                        + "✏️ **" + text("notice.codingAgent.fileChanges") + "** (1):\n- [w1] `write-file a.txt`\n\n"
                        + "🔧 **" + text("notice.codingAgent.willRun") + "** (1):\n- [m1] `mvn verify`");
    }

    @Test
    void failedToolResult_usesTheTranslatedLabels() {
        service.postToolResultComment("o", "r", 1L, request("m1", "mvn", "verify"),
                new ToolResult(false, 2, "boom", ""));

        verify(client).postIssueComment("o", "r", 1L,
                "🔧 **" + text("notice.codingAgent.toolExecution") + "** `[m1]`: `mvn verify`\n\n"
                        + "❌ **" + text("notice.codingAgent.toolFailed") + "** ("
                        + text("notice.codingAgent.exitCode", "2") + ")\n\n```\nboom```\n");
    }

    @Test
    void successComments_useTheTranslatedTextsAndKeepTheAgentName() {
        service.postSuccessComment("o", "r", 1L, null, 5L);
        service.postFollowUpSuccessComment("o", "r", 1L, ImplementationPlan.builder().summary("S2").build(), 6L);

        verify(client).postIssueComment("o", "r", 1L,
                "🤖 **AI Agent**: " + text("notice.codingAgent.implementationComplete", "#5") + "\n\n"
                        + "**" + text("notice.codingAgent.summary") + "**: " + text("notice.codingAgent.noSummary")
                        + "\n\n" + text("notice.codingAgent.reviewChanges"));
        verify(client).postIssueComment("o", "r", 1L,
                "🤖 **AI Agent**: " + text("notice.codingAgent.followUpPushed", "#6") + "\n\n"
                        + "**" + text("notice.codingAgent.summary") + "**: S2");
    }

    private static String text(String key, Object... args) {
        return BotLanguages.text("pl", key, args);
    }

    private static ImplementationPlan.ToolRequest request(String id, String tool, String... args) {
        return ImplementationPlan.ToolRequest.builder().id(id).tool(tool).args(List.of(args)).build();
    }
}
