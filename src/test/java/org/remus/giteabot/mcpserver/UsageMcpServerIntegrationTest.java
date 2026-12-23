package org.remus.giteabot.mcpserver;

import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.remus.giteabot.ai.model.TriggerKind;
import org.remus.giteabot.aiusage.AiInteractionRepository;
import org.remus.giteabot.aiusage.AiToolCallRepository;
import org.remus.giteabot.aiusage.entity.AiInteraction;
import org.remus.giteabot.aiusage.entity.AiToolCall;
import org.remus.giteabot.config.AiUsageProperties;
import org.remus.giteabot.workflowrun.WorkflowRunRepository;
import org.remus.giteabot.workflowrun.entity.WorkflowRun;
import org.remus.giteabot.workflowrun.model.RunStatus;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.ActiveProfiles;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The MCP server end to end: a real HTTP server, the SDK's own Streamable HTTP client, and runs
 * stored in H2. Every run of this test belongs to a project of its own, so runs other tests leave
 * in the shared in-memory database do not count.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class UsageMcpServerIntegrationTest {

    private static final String INIT_BODY = """
            {"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-06-18",
            "capabilities":{},"clientInfo":{"name":"test","version":"1"}}}""";

    @LocalServerPort
    private int port;

    @Autowired
    private McpServerAccessService accessService;
    @Autowired
    private WorkflowRunRepository runRepository;
    @Autowired
    private AiInteractionRepository interactionRepository;
    @Autowired
    private AiToolCallRepository toolCallRepository;
    @Autowired
    private AiUsageProperties usageProperties;
    @Autowired
    private ObjectMapper objectMapper;

    private final HttpClient http = HttpClient.newHttpClient();
    private final List<McpSyncClient> clients = new ArrayList<>();
    private String owner;
    private String project;
    private boolean rawPayloadsBefore;
    private int maxRawPayloadLengthBefore;

    @BeforeEach
    void setUp() {
        owner = "mcp-it-" + UUID.randomUUID();
        project = "mcp-it/" + UUID.randomUUID();
        rawPayloadsBefore = usageProperties.isRawPayloadsEnabled();
        maxRawPayloadLengthBefore = usageProperties.getMaxRawPayloadLength();
    }

    @AfterEach
    void tearDown() {
        clients.forEach(McpSyncClient::closeGracefully);
        accessService.setEnabled(false, "test");
        accessService.revokeToken(owner);
        usageProperties.setRawPayloadsEnabled(rawPayloadsBefore);
        usageProperties.setMaxRawPayloadLength(maxRawPayloadLengthBefore);
    }

    // ------------------------------------------------------------------ access

    @Test
    void withoutOrWithAWrongTokenTheEndpointAnswers401AndNoData() throws Exception {
        accessService.setEnabled(true, "test");
        accessService.generateToken(owner);

        HttpResponse<String> missing = post("/mcp", INIT_BODY, null);
        HttpResponse<String> wrong = post("/mcp", INIT_BODY, "agb_mcp_not-a-token");
        HttpResponse<String> basic = send(request("/mcp", INIT_BODY).header("Authorization", "Basic YWRtaW46YWRtaW4="));

        for (HttpResponse<String> response : List.of(missing, wrong, basic)) {
            assertThat(response.statusCode()).isEqualTo(401);
            assertThat(response.headers().firstValue("WWW-Authenticate")).hasValueSatisfying(
                    value -> assertThat(value).startsWith("Bearer"));
            assertThat(response.body()).doesNotContain("serverInfo").doesNotContain("jsonrpc");
        }
    }

    @Test
    void theEndpointIsNotServedThroughThePermitAllApiChain() throws Exception {
        accessService.setEnabled(true, "test");

        // The permit-all chain covers /api/**: the server is not there, and /mcp is not permit-all.
        assertThat(post("/api/mcp", INIT_BODY, null).statusCode()).isNotEqualTo(200);
        assertThat(post("/mcp", INIT_BODY, null).statusCode()).isEqualTo(401);
    }

    @Test
    void aTokenOpensTheMcpEndpointButNotTheWebInterface() throws Exception {
        accessService.setEnabled(true, "test");
        String token = accessService.generateToken(owner);

        HttpResponse<String> dashboard = send(HttpRequest.newBuilder(URI.create(base() + "/workflow-runs"))
                .header("Authorization", "Bearer " + token).GET());

        assertThat(dashboard.statusCode()).isIn(302, 401, 403);
        assertThat(dashboard.body()).doesNotContain("workflow-runs/list");
    }

    @Test
    void whileDisabledTheEndpointAnswers404EvenWithAValidTokenAndEnablingWorksWithoutRestart() throws Exception {
        String token = accessService.generateToken(owner);

        assertThat(post("/mcp", INIT_BODY, token).statusCode()).isEqualTo(404);

        accessService.setEnabled(true, "test");
        HttpResponse<String> enabled = post("/mcp", INIT_BODY, token);
        assertThat(enabled.statusCode()).isEqualTo(200);
        assertThat(enabled.body()).contains("ai-git-bot-usage");

        accessService.setEnabled(false, "test");
        assertThat(post("/mcp", INIT_BODY, token).statusCode()).isEqualTo(404);
    }

    @Test
    void aRegeneratedOrRevokedTokenStopsWorking() throws Exception {
        accessService.setEnabled(true, "test");
        String first = accessService.generateToken(owner);
        String second = accessService.generateToken(owner);

        assertThat(post("/mcp", INIT_BODY, first).statusCode()).isEqualTo(401);
        assertThat(post("/mcp", INIT_BODY, second).statusCode()).isEqualTo(200);

        accessService.revokeToken(owner);
        assertThat(post("/mcp", INIT_BODY, second).statusCode()).isEqualTo(401);
    }

    // ------------------------------------------------------------------ tools

    @Test
    void anMcpClientListsTheReadOnlyTools() {
        McpSyncClient client = client();

        List<McpSchema.Tool> tools = client.listTools().tools();

        assertThat(tools).extracting(McpSchema.Tool::name).containsExactlyInAnyOrder(
                "list_workflow_runs", "get_workflow_run", "list_run_tool_calls", "get_interaction_payload");
        assertThat(tools).allSatisfy(tool -> assertThat(tool.annotations().readOnlyHint()).isTrue());
    }

    @Test
    void theInputSchemasAreGeneratedFromTheArgumentRecords() {
        McpSyncClient client = client();

        Map<String, JsonNode> schemas = new LinkedHashMap<>();
        client.listTools().tools().forEach(tool ->
                schemas.put(tool.name(), objectMapper.valueToTree(tool.inputSchema())));

        JsonNode listRuns = schemas.get("list_workflow_runs");
        assertThat(listRuns.get("type").asString()).isEqualTo("object");
        assertThat(listRuns.get("additionalProperties").asBoolean()).isFalse();
        assertThat(listRuns.get("required")).isEmpty();
        JsonNode properties = listRuns.get("properties");
        assertThat(properties.get("state").get("enum").toString())
                .isEqualTo("[\"QUEUED\",\"RUNNING\",\"SUCCEEDED\",\"ERROR\",\"CANCELLED\"]");
        assertThat(properties.get("size").get("type").asString()).isEqualTo("integer");
        assertThat(properties.get("size").get("maximum").asInt()).isEqualTo(100);
        assertThat(properties.get("size").get("default").asInt()).isEqualTo(20);
        assertThat(properties.get("dir").get("default").asString()).isEqualTo("DESC");
        assertThat(properties.get("project").get("description").asString()).isEqualTo("owner/name");
        assertThat(schemas.get("get_workflow_run").get("required").toString()).isEqualTo("[\"runId\"]");
        assertThat(schemas.get("get_interaction_payload").get("required").toString())
                .isEqualTo("[\"interactionId\",\"part\"]");
    }

    @Test
    void argumentsOfTheWrongTypeOrOutOfBoundsAreRefusedByName() {
        McpSyncClient client = client();

        McpSchema.CallToolResult missing = rawCall(client, "get_workflow_run", Map.of());
        assertThat(missing.isError()).isTrue();
        assertThat(text(missing)).isEqualTo("runId: required");

        McpSchema.CallToolResult fraction = rawCall(client, "get_workflow_run", Map.of("runId", 2.5));
        assertThat(fraction.isError()).isTrue();
        assertThat(text(fraction)).startsWith("runId: expected a whole number");

        McpSchema.CallToolResult tooLarge = rawCall(client, "list_run_tool_calls",
                Map.of("runId", 1, "argumentsLimit", 70_000));
        assertThat(tooLarge.isError()).isTrue();
        assertThat(text(tooLarge)).isEqualTo("argumentsLimit: must be at most 65535, got 70000");

        McpSchema.CallToolResult badPart = rawCall(client, "get_interaction_payload",
                Map.of("interactionId", 1, "part", "body"));
        assertThat(badPart.isError()).isTrue();
        assertThat(text(badPart)).isEqualTo("part: expected one of [REQUEST, RESPONSE], got 'body'");
    }

    @Test
    void listWorkflowRunsHonoursTheFiltersAndPagesWithoutOverlap() {
        Instant start = Instant.parse("2026-12-01T10:00:00Z");
        List<Long> ids = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            ids.add(run(i % 2 == 0 ? RunStatus.SUCCEEDED : RunStatus.ERROR, start.plusSeconds(60L * i), 40L + i).getId());
        }
        McpSyncClient client = client();

        JsonNode all = call(client, "list_workflow_runs", Map.of("project", project));
        assertThat(all.get("totalRuns").asLong()).isEqualTo(5);
        assertThat(runIds(all)).containsExactly(ids.get(4), ids.get(3), ids.get(2), ids.get(1), ids.get(0));
        assertThat(all.get("runs").get(4).get("started").asString()).isEqualTo("2026-12-01T10:00:00Z");
        assertThat(all.get("runs").get(4).get("trigger").asString()).isEqualTo("PULL_REQUEST");

        JsonNode failed = call(client, "list_workflow_runs", Map.of("project", project, "state", "error"));
        assertThat(runIds(failed)).containsExactly(ids.get(3), ids.get(1));
        assertThat(failed.get("runs").get(0).get("error").asString()).isEqualTo("boom");

        JsonNode byNumber = call(client, "list_workflow_runs", Map.of("project", project, "number", 42));
        assertThat(runIds(byNumber)).containsExactly(ids.get(2));

        JsonNode window = call(client, "list_workflow_runs", Map.of("project", project,
                "from", "2026-12-01T10:01", "to", "2026-12-01T10:03", "tz", "UTC", "dir", "asc"));
        assertThat(runIds(window)).containsExactly(ids.get(1), ids.get(2));

        Set<Long> paged = new HashSet<>();
        for (int page = 1; page <= 3; page++) {
            JsonNode result = call(client, "list_workflow_runs", Map.of("project", project, "size", 2, "page", page));
            assertThat(result.get("totalPages").asInt()).isEqualTo(3);
            for (Long id : runIds(result)) {
                assertThat(paged.add(id)).as("run %s on two pages", id).isTrue();
            }
        }
        assertThat(paged).containsExactlyInAnyOrderElementsOf(ids);
    }

    @Test
    void listWorkflowRunsClampsTheSizeAndRefusesUnknownValues() {
        run(RunStatus.SUCCEEDED, Instant.now(), 1L);
        McpSyncClient client = client();

        assertThat(call(client, "list_workflow_runs", Map.of("project", project, "size", 500)).get("size").asInt())
                .isEqualTo(100);

        McpSchema.CallToolResult badState = rawCall(client, "list_workflow_runs", Map.of("state", "DONE"));
        assertThat(badState.isError()).isTrue();
        assertThat(text(badState)).contains("state").contains("DONE");

        McpSchema.CallToolResult badDate = rawCall(client, "list_workflow_runs", Map.of("from", "yesterday"));
        assertThat(badDate.isError()).isTrue();
        assertThat(text(badDate)).contains("from").contains("yesterday");

        McpSchema.CallToolResult unknown = rawCall(client, "list_workflow_runs", Map.of("botName", "x"));
        assertThat(unknown.isError()).isTrue();
        assertThat(text(unknown)).contains("botName");
    }

    @Test
    void getWorkflowRunReturnsTotalsAndIdsButNoBodies() {
        WorkflowRun run = run(RunStatus.SUCCEEDED, Instant.now(), 7L);
        AiInteraction interaction = interaction(run, 1, "{\"secret-prompt\":true}", "{\"answer\":1}");
        toolCall(interaction, 1, "read_file", true, "{\"path\":\"pom.xml\"}");
        toolCall(interaction, 2, "grep", false, "{\"pattern\":\"x\"}");
        McpSyncClient client = client();

        JsonNode result = call(client, "get_workflow_run", Map.of("runId", run.getId()));

        assertThat(result.get("id").asLong()).isEqualTo(run.getId());
        assertThat(result.get("toolCalls").asLong()).isEqualTo(2);
        assertThat(result.get("failedToolCalls").asLong()).isEqualTo(1);
        assertThat(result.get("inputTokens").asLong()).isEqualTo(100);
        JsonNode interactions = result.get("interactions");
        assertThat(interactions).hasSize(1);
        assertThat(interactions.get(0).get("id").asLong()).isEqualTo(interaction.getId());
        assertThat(interactions.get(0).get("toolCalls")).hasSize(2);
        assertThat(result.toString()).doesNotContain("secret-prompt").doesNotContain("pom.xml");

        McpSchema.CallToolResult missing = rawCall(client, "get_workflow_run", Map.of("runId", Long.MAX_VALUE));
        assertThat(missing.isError()).isTrue();
    }

    @Test
    void listRunToolCallsPagesCallsAndCutsArguments() {
        WorkflowRun run = run(RunStatus.SUCCEEDED, Instant.now(), 7L);
        AiInteraction interaction = interaction(run, 1, null, null);
        String longArguments = "{\"content\":\"" + "x".repeat(5000) + "\"}";
        toolCall(interaction, 1, "write_file", true, longArguments);
        toolCall(interaction, 2, "read_file", true, "{\"path\":\"a\"}");
        toolCall(interaction, 3, "grep", false, "{\"pattern\":\"b\"}");
        McpSyncClient client = client();

        JsonNode first = call(client, "list_run_tool_calls", Map.of("runId", run.getId(), "size", 2,
                "argumentsLimit", 100));
        assertThat(first.get("totalCalls").asLong()).isEqualTo(3);
        assertThat(first.get("calls")).hasSize(2);
        JsonNode arguments = first.get("calls").get(0).get("arguments");
        assertThat(arguments.get("length").asInt()).isEqualTo(longArguments.length());
        assertThat(arguments.get("returned").asInt()).isEqualTo(100);
        assertThat(arguments.get("truncated").asBoolean()).isTrue();
        assertThat(arguments.get("nextOffset").asInt()).isEqualTo(100);
        assertThat(arguments.get("content").asString()).isEqualTo(longArguments.substring(0, 100));

        JsonNode rest = call(client, "list_run_tool_calls", Map.of("runId", run.getId(), "size", 1,
                "argumentsOffset", 100, "argumentsLimit", 65535));
        assertThat(rest.get("calls").get(0).get("arguments").get("content").asString())
                .isEqualTo(longArguments.substring(100));
        assertThat(rest.get("calls").get(0).get("arguments").has("truncated")).isFalse();

        JsonNode second = call(client, "list_run_tool_calls", Map.of("runId", run.getId(), "size", 2, "page", 2));
        assertThat(second.get("calls")).hasSize(1);
        assertThat(second.get("calls").get(0).get("tool").asString()).isEqualTo("grep");
        assertThat(second.get("calls").get(0).get("ok").asBoolean()).isFalse();
    }

    @Test
    void getInteractionPayloadIsRefusedWhileRawPayloadsAreDisabled() {
        usageProperties.setRawPayloadsEnabled(false);
        AiInteraction interaction = interaction(run(RunStatus.SUCCEEDED, Instant.now(), 1L), 1, "{}", "{}");
        McpSyncClient client = client();

        McpSchema.CallToolResult result = rawCall(client, "get_interaction_payload",
                Map.of("interactionId", interaction.getId(), "part", "request"));

        assertThat(result.isError()).isTrue();
        assertThat(text(result)).contains("rawPayloadsDisabled").contains("ai-usage.raw-payloads-enabled");
    }

    @Test
    void getInteractionPayloadReadsOnePartInPagesAndReportsACutAtCapture() {
        usageProperties.setRawPayloadsEnabled(true);
        usageProperties.setMaxRawPayloadLength(50);
        String request = "r".repeat(50);
        AiInteraction interaction = interaction(run(RunStatus.SUCCEEDED, Instant.now(), 1L), 1, request, "{\"ok\":1}");
        McpSyncClient client = client();

        JsonNode head = call(client, "get_interaction_payload",
                Map.of("interactionId", interaction.getId(), "part", "request", "limit", 20));
        assertThat(head.get("length").asInt()).isEqualTo(50);
        assertThat(head.get("offset").asInt()).isZero();
        assertThat(head.get("returned").asInt()).isEqualTo(20);
        assertThat(head.get("truncated").asBoolean()).isTrue();
        assertThat(head.get("nextOffset").asInt()).isEqualTo(20);
        assertThat(head.get("cutAtCapture").asBoolean()).isTrue();
        assertThat(head.get("content").asString()).isEqualTo(request.substring(0, 20));

        JsonNode tail = call(client, "get_interaction_payload",
                Map.of("interactionId", interaction.getId(), "part", "request", "offset", 40, "limit", 20));
        assertThat(tail.get("content").asString()).isEqualTo(request.substring(40));
        assertThat(tail.has("truncated")).isFalse();

        JsonNode response = call(client, "get_interaction_payload",
                Map.of("interactionId", interaction.getId(), "part", "response"));
        assertThat(response.get("content").asString()).isEqualTo("{\"ok\":1}");
        assertThat(response.has("cutAtCapture")).isFalse();
        assertThat(response.toString()).doesNotContain(request);
    }

    // ------------------------------------------------------------------ fixtures and helpers

    private McpSyncClient client() {
        accessService.setEnabled(true, "test");
        String token = accessService.generateToken(owner);
        HttpClientStreamableHttpTransport transport = HttpClientStreamableHttpTransport.builder(base())
                .endpoint("/mcp")
                .httpRequestCustomizer((builder, method, uri, body, context) ->
                        builder.header("Authorization", "Bearer " + token))
                .build();
        McpSyncClient client = McpClient.sync(transport).requestTimeout(Duration.ofSeconds(20)).build();
        client.initialize();
        clients.add(client);
        return client;
    }

    private JsonNode call(McpSyncClient client, String tool, Map<String, Object> arguments) {
        McpSchema.CallToolResult result = rawCall(client, tool, arguments);
        assertThat(result.isError()).as(text(result)).isFalse();
        return objectMapper.readTree(text(result));
    }

    private static McpSchema.CallToolResult rawCall(McpSyncClient client, String tool, Map<String, Object> arguments) {
        return client.callTool(new McpSchema.CallToolRequest(tool, new LinkedHashMap<>(arguments)));
    }

    private static String text(McpSchema.CallToolResult result) {
        return ((McpSchema.TextContent) result.content().getFirst()).text();
    }

    private static List<Long> runIds(JsonNode result) {
        List<Long> ids = new ArrayList<>();
        result.get("runs").forEach(row -> ids.add(row.get("id").asLong()));
        return ids;
    }

    private WorkflowRun run(RunStatus state, Instant startedAt, Long number) {
        String[] coordinates = project.split("/", 2);
        WorkflowRun run = new WorkflowRun();
        run.setWorkflowType("agentic-review");
        run.setBotName("mcp-bot");
        run.setRepoOwner(coordinates[0]);
        run.setRepoName(coordinates[1]);
        run.setTriggerKind(TriggerKind.PULL_REQUEST);
        run.setTriggerNumber(number);
        run.setState(state);
        run.setStartedAt(startedAt);
        run.setEndedAt(startedAt.plusSeconds(30));
        run.setErrorMessage(state == RunStatus.ERROR ? "boom\nat line 2" : null);
        return runRepository.save(run);
    }

    private AiInteraction interaction(WorkflowRun run, int round, String rawRequest, String rawResponse) {
        AiInteraction interaction = new AiInteraction();
        interaction.setWorkflowRun(run);
        interaction.setRoundNumber(round);
        interaction.setAttempt(1);
        interaction.setAiIntegrationName("claude");
        interaction.setStatus(RunStatus.SUCCEEDED);
        interaction.setStartedAt(run.getStartedAt());
        interaction.setDurationMs(1000L);
        interaction.setInputTokens(100);
        interaction.setOutputTokens(10);
        interaction.setRawRequest(rawRequest);
        interaction.setRawResponse(rawResponse);
        return interactionRepository.save(interaction);
    }

    private void toolCall(AiInteraction interaction, int sequence, String tool, boolean success, String arguments) {
        AiToolCall call = new AiToolCall();
        call.setInteraction(interaction);
        call.setSequence(sequence);
        call.setSource("built-in");
        call.setToolName(tool);
        call.setDurationMs(5);
        call.setSuccess(success);
        call.setErrorMessage(success ? null : "no match");
        call.setArguments(arguments);
        toolCallRepository.save(call);
    }

    private String base() {
        return "http://localhost:" + port;
    }

    private HttpRequest.Builder request(String path, String body) {
        return HttpRequest.newBuilder(URI.create(base() + path))
                .header("Content-Type", "application/json")
                .header("Accept", "application/json, text/event-stream")
                .POST(HttpRequest.BodyPublishers.ofString(body));
    }

    private HttpResponse<String> post(String path, String body, String token) throws Exception {
        HttpRequest.Builder builder = request(path, body);
        if (token != null) {
            builder.header("Authorization", "Bearer " + token);
        }
        return send(builder);
    }

    private HttpResponse<String> send(HttpRequest.Builder builder) throws Exception {
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }
}
