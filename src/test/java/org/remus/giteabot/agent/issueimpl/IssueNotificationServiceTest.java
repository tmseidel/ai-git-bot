package org.remus.giteabot.agent.issueimpl;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.remus.giteabot.agent.model.ImplementationPlan;
import org.remus.giteabot.agent.tools.ToolCatalog;
import org.remus.giteabot.config.AgentConfigProperties;
import org.remus.giteabot.config.BotLanguages;
import org.remus.giteabot.repository.RepositoryApiClient;
import org.remus.giteabot.repository.RepositoryPlatform;
import org.remus.giteabot.repository.TestPlatforms;

import java.util.List;

import static org.mockito.Mockito.mock;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * The coding agent's status-comment work items and result comments in a set response language (#689). The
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
    void toolPlanWorkItem_usesTheTranslatedBuckets() {
        String item = service.describeNativeToolPlan("text", List.of(
                request("c1", "cat", "x"), request("w1", "write-file", "a.txt"), request("m1", "mvn", "verify")));

        assertThat(item).isEqualTo("text\n\n"
                + "🔎 **" + text("notice.codingAgent.contextLookups") + "** (1):\n- [c1] `cat x`\n\n"
                + "✏️ **" + text("notice.codingAgent.fileChanges") + "** (1):\n- [w1] `write-file a.txt`\n\n"
                + "🔧 **" + text("notice.codingAgent.willRun") + "** (1):\n- [m1] `mvn verify`");
        verifyNoInteractions(client);
    }

    @Test
    void toolPlanWorkItem_cutsLongModelTextAndArguments() {
        String item = service.describeNativeToolPlan("x".repeat(1000),
                List.of(request("w1", "write-file", "a.txt", "y".repeat(500))));

        assertThat(item).startsWith("x".repeat(600) + "…\n\n")
                .contains("`write-file a.txt " + "y".repeat(40) + "…`")
                .doesNotContain("y".repeat(41));
    }

    @Test
    void toolPlanWorkItem_isNullWithoutTextAndCalls() {
        assertThat(service.describeNativeToolPlan(" ", List.of())).isNull();
    }

    @Test
    void legacyWorkItem_hasTheReasoningAndTheTranslatedLabels() {
        String item = service.describeAiThinking("I will fix it.\n```json\n"
                + "{\"summary\": \"Fix X\", \"runTools\": [{\"tool\": \"mvn\", \"args\": [\"verify\"]}]}\n```");

        assertThat(item).startsWith("I will fix it.")
                .contains("📝 **" + text("notice.codingAgent.summary") + "**: Fix X")
                .contains("🔧 **" + text("notice.codingAgent.willRun") + "** (1):\n- [tool-1] `mvn verify`")
                .doesNotContain("runTools");
    }

    @Test
    void legacyWorkItem_isNullForRoundsThatOnlyReadTheRepository() {
        assertThat(service.describeAiThinking("Let me look.\n```json\n"
                + "{\"requestFiles\": [\"a.txt\"], \"requestTools\": [{\"tool\": \"rg\", \"args\": [\"x\"]}]}\n```"))
                .isNull();
        assertThat(service.describeAiThinking("{\"runTools\": [{\"tool\": \"cat\", \"args\": [\"a.txt\"]}]}"))
                .isNull();
        assertThat(service.describeAiThinking("Just prose, no plan.")).isNull();
    }

    @Test
    void legacyWorkItem_listsRoundsThatChangeFiles() {
        String item = service.describeAiThinking("{\"summary\": \"Edit\", "
                + "\"runTools\": [{\"tool\": \"write-file\", \"args\": [\"a.txt\", \"y\"]}]}");

        assertThat(item).contains("📝 **" + text("notice.codingAgent.summary") + "**: Edit");
    }

    @Test
    void workItem_closesACodeFenceTheCutLeavesOpen() {
        String item = service.describeNativeToolPlan("Here:\n```java\n" + "x".repeat(1000) + "\n```\nDone.",
                List.of(request("w1", "write-file", "a.txt")));

        assertThat(item).startsWith("Here:\n```java\n" + "x".repeat(600 - 14) + "…\n```\n\n");
        assertThat(item.lines().filter(l -> l.startsWith("```")).count()).isEqualTo(2);
    }

    @Test
    void workItem_keepsTheClosingFenceOfALongerOpeningFence() {
        String item = service.describeNativeToolPlan("````md\n```\n" + "x".repeat(1000),
                List.of(request("w1", "write-file", "a.txt")));

        assertThat(item).startsWith("````md\n```\n" + "x".repeat(600 - 11) + "…\n````\n\n");
    }

    @Test
    void workItem_leavesTextWithClosedFencesAlone() {
        String item = service.describeNativeToolPlan("Before\n~~~\ncode\n~~~\nafter",
                List.of(request("w1", "write-file", "a.txt")));

        assertThat(item).startsWith("Before\n~~~\ncode\n~~~\nafter\n\n");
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
