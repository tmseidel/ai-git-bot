package org.remus.giteabot.workflowrun;

import org.hamcrest.Matchers;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.remus.giteabot.admin.AdminUserRepository;
import org.remus.giteabot.admin.SecurityConfig;
import org.remus.giteabot.ai.model.TriggerKind;
import org.remus.giteabot.aiusage.AiUsageService;
import org.remus.giteabot.aiusage.entity.AiToolCall;
import org.remus.giteabot.aiusage.model.AiUsageRawPayload;
import org.remus.giteabot.aiusage.model.InteractionRow;
import org.remus.giteabot.aiusage.model.ToolTotals;
import org.remus.giteabot.workflowrun.entity.WorkflowRun;
import org.remus.giteabot.workflowrun.model.AttemptView;
import org.remus.giteabot.workflowrun.model.BotOption;
import org.remus.giteabot.workflowrun.model.CancelOutcome;
import org.remus.giteabot.workflowrun.model.FilterOptions;
import org.remus.giteabot.workflowrun.model.InteractionDetails;
import org.remus.giteabot.workflowrun.model.RunStatus;
import org.remus.giteabot.workflowrun.model.RunView;
import org.remus.giteabot.workflowrun.model.ToolUsage;
import org.remus.giteabot.workflowrun.model.WorkflowRunFilter;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.security.autoconfigure.SecurityAutoConfiguration;
import org.springframework.boot.security.autoconfigure.web.servlet.SecurityFilterAutoConfiguration;
import org.springframework.boot.security.autoconfigure.web.servlet.ServletWebSecurityAutoConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.matchesPattern;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.view;

@WebMvcTest(WorkflowRunController.class)
@Import(SecurityConfig.class)
@ImportAutoConfiguration({
        SecurityAutoConfiguration.class,
        ServletWebSecurityAutoConfiguration.class,
        SecurityFilterAutoConfiguration.class
})
@ActiveProfiles("test")
class WorkflowRunControllerTest {

    private static final Instant STARTED = Instant.parse("2026-11-20T10:00:00Z");

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private WorkflowRunQueryService queryService;

    @MockitoBean
    private AiUsageService aiUsageService;

    @MockitoBean
    private WorkflowRunCancellationService cancellationService;

    @MockitoBean
    private AdminUserRepository adminUserRepository;

    @Test
    void listRendersRunsWithStateWarningsTriggerLinkAndRounds() throws Exception {
        stubPage(List.of(reviewRun()), true);

        mockMvc.perform(get("/workflow-runs").with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk())
                .andExpect(view().name("workflow-runs/list"))
                .andExpect(content().string(containsString("#42")))
                .andExpect(content().string(containsString("Succeeded")))
                .andExpect(content().string(containsString("Round limit reached")))
                .andExpect(content().string(containsString("Output truncated")))
                .andExpect(content().string(containsString("Agentic PR Review")))
                .andExpect(content().string(containsString("href=\"https://git/owner/repo/pulls/7\"")))
                .andExpect(content().string(containsString("PR #7")))
                .andExpect(content().string(containsString("attempt 2")))
                .andExpect(content().string(containsString("529 overloaded")))
                .andExpect(content().string(containsString("/workflow-runs/interactions/101")))
                .andExpect(content().string(containsString("id=\"interactionModal\"")))
                .andExpect(content().string(containsString("<tbody data-rounds>")))
                .andExpect(content().string(containsString("Only runs with failed AI calls")));
    }

    @Test
    void listOffersAnOptInAutoRefreshAndMarksWhatItReplaces() throws Exception {
        stubPage(List.of(reviewRun()), false);

        mockMvc.perform(get("/workflow-runs").with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("<label class=\"small text-nowrap mb-0\" for=\"autoRefreshInterval\">Auto refresh</label>")))
                // off until the user picks an interval; the browser restores the choice
                .andExpect(content().string(containsString("<option value=\"0\" selected=\"selected\">Off</option>")))
                .andExpect(content().string(matchesPattern("(?s).*<option value=\"10\">10 s</option>.*<option value=\"60\">60 s</option>.*")))
                .andExpect(content().string(containsString("id=\"runsCard\" data-refresh-region")))
                .andExpect(content().string(containsString("id=\"runStates\" data-refresh-region")));
    }

    @Test
    void queuedRunIsShownWithItsStateAndHowLongRunsWaited() throws Exception {
        Instant now = STARTED.plusSeconds(20);
        WorkflowRun queued = run(43L, RunStatus.QUEUED);
        queued.setQueuedAt(STARTED);
        queued.setStartedAt(STARTED);
        WorkflowRun waited = run(44L, RunStatus.SUCCEEDED);
        waited.setQueuedAt(STARTED);
        waited.setStartedAt(STARTED.plusSeconds(12));
        waited.setEndedAt(STARTED.plusSeconds(15));
        RunView queuedView = RunView.of(queued, List.of(), null, now);
        RunView waitedView = RunView.of(waited, List.of(), null, now);

        // A queued run has not started: no duration yet, and its wait is the time so far.
        assertEquals(0, queuedView.durationMs());
        assertEquals(20_000, queuedView.queuedMs());
        // A run that waited: the duration excludes the 12 s it was queued.
        assertEquals(3_000, waitedView.durationMs());
        assertEquals(12_000, waitedView.queuedMs());
        assertEquals(0, reviewRun().queuedMs());

        stubPage(List.of(queuedView, waitedView), false);
        mockMvc.perform(get("/workflow-runs").with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("bi-clock")))
                .andExpect(content().string(containsString("Queued for")))
                .andExpect(content().string(containsString("data-duration-ms=\"12000\"")))
                .andExpect(content().string(containsString("state=QUEUED")));
    }

    @Test
    void runWithoutAiRequestsSaysSoInsteadOfAnEmptyRoundsTable() throws Exception {
        WorkflowRun skipped = run(45L, RunStatus.SUCCEEDED);
        skipped.setStartedAt(STARTED);
        skipped.setEndedAt(STARTED.plusSeconds(2));
        stubPage(List.of(RunView.of(skipped, List.of(), null, STARTED.plusSeconds(5))), false);

        mockMvc.perform(get("/workflow-runs").with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("No AI requests so far.")));
    }

    @Test
    void runWithAiRequestsHasNoEmptyRoundsNote() throws Exception {
        stubPage(List.of(reviewRun()), false);

        mockMvc.perform(get("/workflow-runs").with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk())
                .andExpect(content().string(not(containsString("No AI requests so far."))));
    }

    @Test
    void rawPayloadSectionIsOnlyRenderedWhenCaptureIsEnabled() throws Exception {
        when(queryService.interactionDetails(101L)).thenReturn(Optional.of(details()));

        when(queryService.rawPayloadsEnabled()).thenReturn(false);
        mockMvc.perform(get("/workflow-runs/interactions/101").with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk())
                .andExpect(content().string(not(containsString("id=\"interactionRaw\""))));

        when(queryService.rawPayloadsEnabled()).thenReturn(true);
        mockMvc.perform(get("/workflow-runs/interactions/101").with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("id=\"interactionRaw\"")))
                .andExpect(content().string(containsString("/workflow-runs/interactions/101/raw")));
    }

    @Test
    void failedInteractionShowsItsErrorAndNoTokenUsage() throws Exception {
        InteractionRow row = new InteractionRow(102L, 42L, 2, 1,
                "claude", RunStatus.ERROR, STARTED, 120_000L, null, 0, 0, 0, 0, "Timeout after 120 s");
        when(queryService.interactionDetails(102L)).thenReturn(Optional.of(
                new InteractionDetails(row, "java.net.http.HttpTimeoutException", details().run(), 2, null, List.of())));

        mockMvc.perform(get("/workflow-runs/interactions/102").with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Timeout after 120 s")))
                .andExpect(content().string(containsString("java.net.http.HttpTimeoutException")))
                .andExpect(content().string(containsString("Failed after")))
                .andExpect(content().string(containsString("No response received")))
                .andExpect(content().string(containsString("Not reported")));
    }

    /** Still waiting for the provider: the time so far, no end time and no model/tools split. */
    @Test
    void runningInteractionShowsTheTimeSoFar() throws Exception {
        Instant started = Instant.now().minusSeconds(90);
        InteractionRow row = new InteractionRow(103L, 42L, 3, 1,
                "claude", RunStatus.RUNNING, started, null, null, 0, 0, 0, 0, null);
        when(queryService.interactionDetails(103L)).thenReturn(Optional.of(
                new InteractionDetails(row, null, details().run(), 3, null, List.of())));

        String html = mockMvc.perform(get("/workflow-runs/interactions/103").with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        Matcher duration = Pattern.compile("data-duration-ms=\"(\\d+)\"").matcher(html);
        assertThat(duration.find()).isTrue();
        assertThat(Long.parseLong(duration.group(1))).isBetween(90_000L, 120_000L);
        assertThat(html).contains("so far").doesNotContain("ended").doesNotContain("split-model");
    }

    /** 10 output tokens in 2 s; the failed attempt's 500 ms are left out of the run's figure. */
    @Test
    void listShowsTheEstimatedOutputSpeedPerAttemptAndPerRun() throws Exception {
        stubPage(List.of(reviewRun()), false);

        String html = mockMvc.perform(get("/workflow-runs").with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        assertThat(html).contains("Output speed").contains("Tokens/s");
        // The disclaimer sits in an info icon's tooltip: once in the run's details, once in the rounds table.
        assertThat(html.split("can read noticeably lower", -1)).hasSize(3);
        // Info icons: the output speed in the run's details and the rounds table, and the cache hit rate.
        assertThat(html.split("class=\"bi bi-info-circle text-secondary\" tabindex=\"0\"", -1)).hasSize(4);
        assertThat(Pattern.compile("data-decimal=\"5\\.0\"").matcher(html).results().count()).isEqualTo(2);
    }

    @Test
    void interactionDetailsShowTheEstimatedOutputSpeed() throws Exception {
        when(queryService.interactionDetails(101L)).thenReturn(Optional.of(details()));

        mockMvc.perform(get("/workflow-runs/interactions/101").with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Output speed")))
                .andExpect(content().string(containsString("data-decimal=\"5.0\"")))
                .andExpect(content().string(containsString("data-bs-toggle=\"tooltip\"")));
    }

    /** Links are form-encoded: a plain "+" in the query would reach the server as a space. */
    @Test
    void listLinksKeepAPlusInTheTimeZone() throws Exception {
        stubPage(List.of(reviewRun()), false);

        mockMvc.perform(get("/workflow-runs").with(user("admin").roles("ADMIN")).param("tz", "Etc/GMT+1"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("tz=Etc%2FGMT%2B1")))
                .andExpect(content().string(not(containsString("tz=Etc/GMT+1"))));
    }

    @Test
    void emptyListShowsAHint() throws Exception {
        stubPage(List.of(), false);

        mockMvc.perform(get("/workflow-runs").with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("No workflow runs recorded yet.")));
    }

    @Test
    void queryParametersBecomeTheFilterAndDatesAreReadInTheBrowsersTimeZone() throws Exception {
        stubPage(List.of(), false);

        mockMvc.perform(get("/workflow-runs").with(user("admin").roles("ADMIN"))
                        .param("runId", "5").param("project", "owner/repo").param("number", "7")
                        .param("type", "agentic-review").param("bot", "3").param("state", "error")
                        .param("warnings", "true").param("failedCalls", "true")
                        .param("from", "2026-11-20T08:30").param("to", "2026-11-21T00:00")
                        .param("tz", "Europe/Berlin").param("page", "2").param("size", "50").param("dir", "asc"))
                .andExpect(status().isOk());

        ArgumentCaptor<WorkflowRunFilter> filter = ArgumentCaptor.forClass(WorkflowRunFilter.class);
        verify(queryService).findRuns(filter.capture(), eq(1), eq(50), eq(true));
        ZoneId berlin = ZoneId.of("Europe/Berlin");
        assertThat(filter.getValue()).isEqualTo(new WorkflowRunFilter(5L, "owner/repo", 7L, "agentic-review", 3L,
                RunStatus.ERROR, true, true, LocalDateTime.parse("2026-11-20T08:30").atZone(berlin).toInstant(),
                LocalDateTime.parse("2026-11-21T00:00").atZone(berlin).toInstant()));
    }

    @Test
    void unknownStateAndTimeZoneAreIgnored() throws Exception {
        stubPage(List.of(), false);

        mockMvc.perform(get("/workflow-runs").with(user("admin").roles("ADMIN"))
                        .param("state", "bogus").param("tz", "Not/AZone").param("from", "2026-11-20T08:30"))
                .andExpect(status().isOk());

        ArgumentCaptor<WorkflowRunFilter> filter = ArgumentCaptor.forClass(WorkflowRunFilter.class);
        verify(queryService).findRuns(filter.capture(), eq(0), eq(20), eq(false));
        assertThat(filter.getValue().state()).isNull();
        assertThat(filter.getValue().startedFrom())
                .isEqualTo(LocalDateTime.parse("2026-11-20T08:30").atZone(ZoneId.systemDefault()).toInstant());
    }

    private static InteractionDetails details() {
        WorkflowRun run = new WorkflowRun();
        run.setId(42L);
        run.setWorkflowType("agentic-review");
        run.setRepoOwner("owner");
        run.setRepoName("repo");
        run.setTriggerKind(TriggerKind.PULL_REQUEST);
        run.setTriggerNumber(7L);
        AiToolCall call = new AiToolCall();
        call.setSequence(1);
        call.setSource("github");
        call.setToolName("get_file_contents");
        call.setDurationMs(300);
        call.setErrorMessage("<script>404</script>");
        InteractionRow row = new InteractionRow(101L, 42L, 1, 2,
                "claude", RunStatus.SUCCEEDED, STARTED, 2_000L, "TOOL_USE", 100, 10, 50, 0, null);
        return new InteractionDetails(row, null, run, 2, "https://git/owner/repo/pulls/7", List.of(call));
    }

    @Test
    void interactionDetailsAreServedAsAnEscapedHtmlFragment() throws Exception {
        when(queryService.interactionDetails(101L)).thenReturn(Optional.of(details()));

        mockMvc.perform(get("/workflow-runs/interactions/101").with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("get_file_contents")))
                .andExpect(content().string(containsString("https://git/owner/repo/pulls/7")))
                .andExpect(content().string(containsString("&lt;script&gt;404&lt;/script&gt;")))
                .andExpect(content().string(Matchers.not(containsString("<script>404"))))
                .andExpect(content().string(containsString("title=\"Previous round (W)\"")))
                .andExpect(content().string(containsString("title=\"Next round (S)\"")));
    }

    @Test
    void missingInteractionAndDisabledRawPayloadsAre404() throws Exception {
        when(queryService.interactionDetails(9L)).thenReturn(Optional.empty());
        when(queryService.rawPayload(9L)).thenReturn(Optional.empty());

        mockMvc.perform(get("/workflow-runs/interactions/9").with(user("admin").roles("ADMIN")))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/workflow-runs/interactions/9/raw").with(user("admin").roles("ADMIN")))
                .andExpect(status().isNotFound());
    }

    @Test
    void rawPayloadsAreServedWhenAvailable() throws Exception {
        when(queryService.rawPayload(101L)).thenReturn(Optional.of(new AiUsageRawPayload("{\"q\":1}", null)));

        mockMvc.perform(get("/workflow-runs/interactions/101/raw").with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rawRequest").value("{\"q\":1}"));
    }

    @Test
    void payloadSectionOffersPrettyAndJsonViews() throws Exception {
        when(queryService.interactionDetails(101L)).thenReturn(Optional.of(details()));
        when(queryService.rawPayloadsEnabled()).thenReturn(true);

        mockMvc.perform(get("/workflow-runs/interactions/101").with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("data-pretty-url=\"/workflow-runs/interactions/101/pretty\"")))
                .andExpect(content().string(containsString("data-json-editor-url=\"/js/json-editor.js\"")))
                .andExpect(content().string(containsString("id=\"payloadViewPretty\" value=\"pretty\" autocomplete=\"off\" checked")))
                .andExpect(content().string(containsString("data-payload-view=\"json\" class=\"d-none\"")));
    }

    @Test
    void prettyViewRendersTheConversationEscaped() throws Exception {
        String request = """
                {"model":"claude-sonnet-4-5","max_tokens":8192,"system":[{"type":"text","text":"You review code."}],
                 "tools":[{"name":"read-file","description":"Reads a file."}],
                 "messages":[{"role":"user","content":"Review <script>alert(1)</script> please"},
                   {"role":"assistant","content":[{"type":"tool_use","id":"t1","name":"read-file","input":{"path":"a"}}]},
                   {"role":"user","content":[{"type":"tool_result","tool_use_id":"t1","content":"<b>file</b>"}]}]}
                """;
        String response = """
                {"type":"message","model":"claude-sonnet-4-5","stop_reason":"end_turn",
                 "content":[{"type":"text","text":"Looks fine."}]}
                """;
        when(queryService.prettyPayload(101L)).thenReturn(Optional.of(
                PayloadPrettifier.prettify(new AiUsageRawPayload(request, response), 65_535)));

        String html = mockMvc.perform(get("/workflow-runs/interactions/101/pretty").with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        assertThat(html).contains("You review code.", "System prompt", "16 characters", "Tools", "read-file", "Reads a file.",
                "History", "2 messages", "Latest input", "Tool result", "Result of", "Tool call",
                "Looks fine.", "<code>end_turn</code>", "no tool calls", "3 messages", "1 tool", "max tokens 8,192");
        assertThat(html).contains("Review &lt;script&gt;alert(1)&lt;/script&gt; please", "&lt;b&gt;file&lt;/b&gt;");
        assertThat(html).doesNotContain("<script>alert(1)", "<b>file</b>");
        assertThat(html).contains("id=\"pretty-101-latest\"", "data-bs-target=\"#pretty-101-history\"");
    }

    @Test
    void prettyViewExplainsPayloadsItCannotShow() throws Exception {
        when(queryService.prettyPayload(101L)).thenReturn(Optional.of(
                PayloadPrettifier.prettify(new AiUsageRawPayload("{\"messages\":[{\"ro", "{\"output\":1}"), 15)));

        mockMvc.perform(get("/workflow-runs/interactions/101/pretty").with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("data-pretty-notice=\"truncated\"")))
                .andExpect(content().string(containsString("cut at 15 characters")))
                .andExpect(content().string(containsString("data-pretty-notice=\"unrecognised\"")))
                .andExpect(content().string(not(containsString("data-pretty-meta"))));
    }

    @Test
    void prettyViewIsTranslated() throws Exception {
        when(queryService.prettyPayload(101L)).thenReturn(Optional.of(PayloadPrettifier.prettify(
                new AiUsageRawPayload("{\"messages\":[{\"role\":\"user\",\"content\":\"Hi\"}]}", null), 65_535)));

        mockMvc.perform(get("/workflow-runs/interactions/101/pretty").locale(Locale.GERMAN).with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Letzte Eingabe")))
                .andExpect(content().string(containsString("1 Nachricht")))
                .andExpect(content().string(containsString("Nicht erfasst.")));
    }

    @Test
    void prettyViewIs404WithoutPayloads() throws Exception {
        when(queryService.prettyPayload(9L)).thenReturn(Optional.empty());

        mockMvc.perform(get("/workflow-runs/interactions/9/pretty").with(user("admin").roles("ADMIN")))
                .andExpect(status().isNotFound());
    }

    @Test
    void exportStreamsTheFilteredRunsAsADownload() throws Exception {
        doAnswer(invocation -> {
            OutputStream out = invocation.getArgument(1);
            out.write("[{\"id\":42}]".getBytes(StandardCharsets.UTF_8));
            return null;
        }).when(queryService).export(any(), any());

        mockMvc.perform(get("/workflow-runs/export").with(user("admin").roles("ADMIN")).param("state", "ERROR"))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Disposition", containsString("workflow-runs.json")))
                .andExpect(content().string("[{\"id\":42}]"));

        ArgumentCaptor<WorkflowRunFilter> filter = ArgumentCaptor.forClass(WorkflowRunFilter.class);
        verify(queryService).export(filter.capture(), any());
        assertThat(filter.getValue().state()).isEqualTo(RunStatus.ERROR);
    }

    // ---- Stop agent (#764) ----

    @Test
    void onlyQueuedAndRunningRunsOfferACancelButton_andARequestedOneIsDisabled() throws Exception {
        WorkflowRun requested = startedRun(55L, RunStatus.RUNNING);
        when(cancellationService.requestedRunIds()).thenReturn(Set.of(55L));
        stubPage(List.of(runView(startedRun(50L, RunStatus.RUNNING)), runView(startedRun(51L, RunStatus.QUEUED)),
                runView(startedRun(52L, RunStatus.SUCCEEDED)), runView(startedRun(53L, RunStatus.ERROR)),
                runView(startedRun(54L, RunStatus.CANCELLED)), runView(requested)), false);

        String html = mockMvc.perform(get("/workflow-runs").param("state", "RUNNING")
                        .with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);

        assertThat(cancelForm(html, 50)).contains("name=\"_csrf\"")
                .contains("name=\"returnTo\" value=\"/workflow-runs?state=RUNNING&amp;page=1&amp;size=20&amp;dir=desc\"")
                .contains("data-confirm=\"Cancel workflow run #50? A running run finishes its current AI round")
                .doesNotContain("disabled");
        assertThat(cancelForm(html, 51)).doesNotContain("disabled");
        assertThat(html).doesNotContain("/workflow-runs/52/cancel")
                .doesNotContain("/workflow-runs/53/cancel")
                .doesNotContain("/workflow-runs/54/cancel");
        assertThat(cancelForm(html, 55)).contains("disabled=\"disabled\"")
                .contains("Cancellation requested: the run stops before its next AI round.");
    }

    @Test
    void aCancelledRunHasItsOwnBadgeAndStateFilterWithItsCount() throws Exception {
        stubPage(List.of(runView(startedRun(54L, RunStatus.CANCELLED))), false);
        Map<RunStatus, Long> counts = new EnumMap<>(RunStatus.class);
        for (RunStatus state : RunStatus.values()) {
            counts.put(state, 0L);
        }
        counts.put(RunStatus.CANCELLED, 3L);
        when(queryService.countByState(any())).thenReturn(counts);

        mockMvc.perform(get("/workflow-runs").with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString(
                        "class=\"badge text-bg-dark\"><i class=\"bi bi-slash-circle\" aria-hidden=\"true\"></i> <span>Cancelled</span>")))
                .andExpect(content().string(matchesPattern(
                        "(?s).*state=CANCELLED[^\"]*\"[^>]*>\\s*<span>Cancelled</span>\\s*<span class=\"badge text-bg-secondary ms-1\">3</span>.*")));
    }

    @Test
    void cancelAsksTheServiceAndReturnsToTheList() throws Exception {
        when(cancellationService.cancel(50L)).thenReturn(CancelOutcome.REQUESTED);

        mockMvc.perform(post("/workflow-runs/50/cancel").param("returnTo", "/workflow-runs?state=RUNNING&page=2")
                        .with(user("admin").roles("ADMIN")).with(csrf()))
                .andExpect(redirectedUrl("/workflow-runs?state=RUNNING&page=2"))
                .andExpect(flash().attribute("success",
                        "Cancellation of workflow run #50 requested: it stops before its next AI round."));

        verify(cancellationService).cancel(50L);
    }

    @Test
    void cancelOfAQueuedRunReportsItCancelled_andARepeatedOrLateRequestReportsThatNothingChanged() throws Exception {
        when(cancellationService.cancel(51L)).thenReturn(CancelOutcome.CANCELLED, CancelOutcome.FINISHED);

        mockMvc.perform(post("/workflow-runs/51/cancel").with(user("admin").roles("ADMIN")).with(csrf()))
                .andExpect(redirectedUrl("/workflow-runs"))
                .andExpect(flash().attribute("success", "Workflow run #51 was cancelled."));
        mockMvc.perform(post("/workflow-runs/51/cancel").with(user("admin").roles("ADMIN")).with(csrf()))
                .andExpect(redirectedUrl("/workflow-runs"))
                .andExpect(flash().attribute("success", "Workflow run #51 has already ended; nothing was changed."));
    }

    @Test
    void cancelOfAnUnknownRunReportsAnError() throws Exception {
        when(cancellationService.cancel(999L)).thenReturn(CancelOutcome.NOT_FOUND);

        mockMvc.perform(post("/workflow-runs/999/cancel").with(user("admin").roles("ADMIN")).with(csrf()))
                .andExpect(redirectedUrl("/workflow-runs"))
                .andExpect(flash().attribute("error", "Workflow run #999 does not exist."));
    }

    @Test
    void cancelWithoutACsrfTokenOrLoginIsRejected() throws Exception {
        mockMvc.perform(post("/workflow-runs/50/cancel").with(user("admin").roles("ADMIN")))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/workflow-runs/50/cancel").with(csrf()))
                .andExpect(status().is3xxRedirection());

        verify(cancellationService, never()).cancel(anyLong());
    }

    @Test
    void cancelReturnsOnlyToTheRunList() {
        assertThat(WorkflowRunController.safeReturnTo("/workflow-runs?state=QUEUED&project=owner%2Frepo&page=1"))
                .isEqualTo("/workflow-runs?state=QUEUED&project=owner%2Frepo&page=1");
        for (String foreign : new String[]{null, "", "//evil.example/workflow-runs", "https://evil.example",
                "/workflow-runs/../admin", "/workflow-runsX", "/workflow-runs?x=\r\nSet-Cookie:a", "/workflow-runs?x={y}",
                "/bots"}) {
            assertThat(WorkflowRunController.safeReturnTo(foreign)).as(foreign).isEqualTo("/workflow-runs");
        }
    }

    /** The cancel form of run {@code id} in the rendered list. */
    private static String cancelForm(String html, long id) {
        Matcher form = Pattern.compile("(?s)<form[^>]*action=\"/workflow-runs/" + id + "/cancel\".*?</form>").matcher(html);
        assertThat(form.find()).as("cancel form of run " + id).isTrue();
        return form.group();
    }

    private static WorkflowRun startedRun(long id, RunStatus state) {
        WorkflowRun run = run(id, state);
        run.setStartedAt(STARTED);
        if (RunStatus.FINISHED.contains(state)) {
            run.setEndedAt(STARTED.plusSeconds(10));
        }
        return run;
    }

    private static RunView runView(WorkflowRun run) {
        return RunView.of(run, List.of(), null, STARTED.plusSeconds(20));
    }

    @Test
    void clearRemovesFinishedRunsAndRedirects() throws Exception {
        mockMvc.perform(post("/workflow-runs/clear").with(user("admin").roles("ADMIN")).with(csrf()))
                .andExpect(redirectedUrl("/workflow-runs"));

        verify(aiUsageService).clearUsage();
    }

    @Test
    void theOldUsagePageIsGone() throws Exception {
        mockMvc.perform(get("/usage").with(user("admin").roles("ADMIN")))
                .andExpect(status().isNotFound());
    }

    @Test
    void expandedRunLoadsItsToolsViewOnDemand() throws Exception {
        stubPage(List.of(reviewRun()), false);

        mockMvc.perform(get("/workflow-runs").with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("data-bs-target=\"#run-42-tools\"")))
                .andExpect(content().string(containsString("data-tools-url=\"/workflow-runs/42/tools\"")))
                .andExpect(content().string(not(containsString("tool-usage-table"))));
    }

    @Test
    void runToolsFragmentShowsToolsBySourceWithErrorsAndTheSlowestCall() throws Exception {
        when(queryService.toolUsageOfRun(42L)).thenReturn(ToolUsage.of(List.of(
                        new ToolUsage.CallGroup("built-in", "read_file", 1L, 0L, 12L, 12L, 12L, 1L),
                        new ToolUsage.CallGroup("jira", "get_issue", 2L, 1L, 720L, 80L, 640L, 1L)),
                List.of(new ToolUsage.SlowestCall("built-in", "read_file", 101L),
                        new ToolUsage.SlowestCall("jira", "get_issue", 102L)),
                Stream.of(new ToolUsage.ErrorGroup("jira", "get_issue", "401 Unauthorized", 1L, 103L)), 1));

        mockMvc.perform(get("/workflow-runs/42/tools").with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Built-in tools")))
                .andExpect(content().string(containsString("MCP server jira")))
                .andExpect(content().string(containsString("get_issue")))
                .andExpect(content().string(containsString("401 Unauthorized")))
                .andExpect(content().string(containsString("id=\"run-42-errors-0-0\"")))
                // the slowest get_issue call and the latest 401 open their rounds
                .andExpect(content().string(containsString("/workflow-runs/interactions/102")))
                .andExpect(content().string(containsString("/workflow-runs/interactions/103")))
                // a fragment, and the per-run table does not compare runs
                .andExpect(content().string(not(containsString("<html"))))
                .andExpect(content().string(not(containsString("Calls / run"))));
    }

    @Test
    void runWithoutToolCallsSaysSoInItsToolsView() throws Exception {
        when(queryService.toolUsageOfRun(42L)).thenReturn(ToolUsage.none(1));

        mockMvc.perform(get("/workflow-runs/42/tools").with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("No tool calls in this run.")));
    }

    @Test
    void toolUsageTabAggregatesTheFilteredRunsAndKeepsTheFilters() throws Exception {
        stubPage(List.of(reviewRun()), false);
        when(queryService.toolUsage(any(), anyLong())).thenReturn(ToolUsage.of(
                List.of(new ToolUsage.CallGroup("jira", "get_issue", 2L, 1L, 800L, 300L, 500L, 2L)),
                List.of(new ToolUsage.SlowestCall("jira", "get_issue", 21L)),
                Stream.of(new ToolUsage.ErrorGroup("jira", "get_issue", null, 1L, 21L)), 4));

        mockMvc.perform(get("/workflow-runs/tools").param("bot", "1").with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk())
                .andExpect(view().name("workflow-runs/tools"))
                .andExpect(content().string(containsString("Runs: 4")))
                .andExpect(content().string(containsString("Calls / run")))
                .andExpect(content().string(containsString("No error message")))
                .andExpect(content().string(containsString("/workflow-runs/interactions/21")))
                .andExpect(content().string(containsString("id=\"interactionModal\"")))
                // the filters and the state links stay on this tab; the other tab keeps the filters
                .andExpect(content().string(containsString("action=\"/workflow-runs/tools\"")))
                .andExpect(content().string(containsString("href=\"/workflow-runs/tools?bot=1&amp;state=SUCCEEDED")))
                .andExpect(content().string(containsString("href=\"/workflow-runs?bot=1")))
                .andExpect(content().string(not(containsString("id=\"expandAllRuns\""))))
                // auto refresh updates the tool usage and the state counts here
                .andExpect(content().string(containsString("id=\"autoRefreshInterval\"")))
                .andExpect(content().string(containsString("id=\"toolUsageCard\" data-refresh-region")))
                .andExpect(content().string(containsString("id=\"runStates\" data-refresh-region")))
                // an open error list is found again by its tool, whatever its position after a refresh
                .andExpect(content().string(containsString("data-tool-errors=\"all/jira/get_issue\"")));
        // the matching runs are taken from the state counts rather than counted again
        ArgumentCaptor<WorkflowRunFilter> filter = ArgumentCaptor.forClass(WorkflowRunFilter.class);
        verify(queryService).toolUsage(filter.capture(), eq(1L));
        assertThat(filter.getValue().botId()).isEqualTo(1L);
    }

    @Test
    void toolUsageTabWithoutCallsSaysSo() throws Exception {
        stubPage(List.of(), false);
        when(queryService.toolUsage(any(), anyLong())).thenReturn(ToolUsage.none(3));

        mockMvc.perform(get("/workflow-runs/tools").with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("No tool calls in the runs matching the filters.")));
    }

    private void stubPage(List<RunView> runs, boolean rawPayloads) {
        Page<RunView> page = new PageImpl<>(runs, PageRequest.of(0, 20), runs.size());
        when(queryService.findRuns(any(), anyInt(), anyInt(), anyBoolean())).thenReturn(page);
        Map<RunStatus, Long> counts = new EnumMap<>(RunStatus.class);
        counts.put(RunStatus.SUCCEEDED, (long) runs.size());
        counts.put(RunStatus.ERROR, 0L);
        counts.put(RunStatus.RUNNING, 0L);
        counts.put(RunStatus.QUEUED, 0L);
        counts.put(RunStatus.CANCELLED, 0L);
        when(queryService.countByState(any())).thenReturn(counts);
        when(queryService.filterOptions()).thenReturn(new FilterOptions(List.of("owner/repo"),
                List.of("agentic-review"), List.of(new BotOption(1L, "Default Bot"))));
        when(queryService.rawPayloadsEnabled()).thenReturn(rawPayloads);
    }

    private static WorkflowRun run(long id, RunStatus state) {
        WorkflowRun run = new WorkflowRun();
        run.setId(id);
        run.setWorkflowType("review");
        run.setState(state);
        return run;
    }

    private static RunView reviewRun() {
        WorkflowRun run = new WorkflowRun();
        run.setId(42L);
        run.setWorkflowType("agentic-review");
        run.setBotId(1L);
        run.setBotName("Default Bot");
        run.setAiIntegrationName("claude");
        run.setGitIntegrationName("gitea");
        run.setRepoOwner("owner");
        run.setRepoName("repo");
        run.setTriggerKind(TriggerKind.PULL_REQUEST);
        run.setTriggerNumber(7L);
        run.setState(RunStatus.SUCCEEDED);
        run.setStartedAt(STARTED);
        run.setEndedAt(STARTED.plusSeconds(30));
        run.setRoundLimitReached(true);
        InteractionRow failed = new InteractionRow(100L, 42L, 1, 1, "claude", RunStatus.ERROR, STARTED, 500L, null,
                0, 0, 0, 0, "529 overloaded");
        InteractionRow retried = new InteractionRow(101L, 42L, 1, 2, "claude", RunStatus.SUCCEEDED,
                STARTED.plusSeconds(1), 2_000L, "MAX_TOKENS", 100, 10, 50, 0, null);
        return RunView.of(run, List.of(
                new AttemptView(failed, ToolTotals.none(100L), false),
                new AttemptView(retried, new ToolTotals(101L, 2, 1, 400), true)),
                "https://git/owner/repo/pulls/7", STARTED.plusSeconds(60));
    }
}
