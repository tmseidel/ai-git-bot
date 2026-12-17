package org.remus.giteabot.mcpserver;

import io.modelcontextprotocol.json.McpJsonDefaults;
import io.modelcontextprotocol.json.McpJsonMapper;
import io.modelcontextprotocol.server.McpStatelessServerFeatures;
import io.modelcontextprotocol.spec.McpSchema;
import lombok.extern.slf4j.Slf4j;
import org.remus.giteabot.aiusage.entity.AiToolCall;
import org.remus.giteabot.aiusage.model.AiUsageRawPayload;
import org.remus.giteabot.aiusage.model.InteractionRow;
import org.remus.giteabot.aiusage.model.ToolCallRow;
import org.remus.giteabot.util.TextSupport;
import org.remus.giteabot.workflowrun.WorkflowRunQueryService;
import org.remus.giteabot.workflowrun.entity.WorkflowRun;
import org.remus.giteabot.workflowrun.model.AttemptView;
import org.remus.giteabot.workflowrun.model.RunView;
import org.remus.giteabot.workflowrun.model.WorkflowRunFilter;
import org.remus.giteabot.workflowrun.model.WorkflowRunFilterForm;
import org.springframework.data.domain.Page;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * The tools of the read-only MCP server: workflow runs, filtered like the Workflow runs page, and
 * on request one run's interactions, tool calls and raw payloads. Everything is read through
 * {@link WorkflowRunQueryService}; no tool changes anything.
 *
 * <p>Responses are compact JSON meant for an agent's context window: list responses carry counters
 * and one-line summaries only, bodies (tool arguments, raw payloads) come from the single-item
 * tools in pages of {@code offset}/{@code limit}, and absent or {@code false} values are left
 * out.</p>
 */
@Slf4j
@Component
public class UsageMcpTools {

    static final String LIST_RUNS = "list_workflow_runs";
    static final String GET_RUN = "get_workflow_run";
    static final String LIST_TOOL_CALLS = "list_run_tool_calls";
    static final String GET_PAYLOAD = "get_interaction_payload";

    /** One-line summaries (error messages) are cut here in list responses. */
    static final int SUMMARY_LENGTH = 200;

    static final int DEFAULT_ARGUMENTS_LIMIT = 2_000;
    static final int MAX_ARGUMENTS_LIMIT = 65_535;
    static final int DEFAULT_PAYLOAD_LIMIT = 20_000;
    static final int MAX_PAYLOAD_LIMIT = 200_000;

    private static final Set<String> LIST_RUNS_ARGUMENTS = Set.of("runId", "project", "number", "type", "bot",
            "state", "warnings", "failedCalls", "from", "to", "tz", "page", "size", "dir");

    private static final McpSchema.ToolAnnotations READ_ONLY =
            new McpSchema.ToolAnnotations(null, true, false, true, false, null);

    private final WorkflowRunQueryService queryService;
    private final ObjectMapper objectMapper;
    private final McpJsonMapper mcpJsonMapper = McpJsonDefaults.getMapper();

    public UsageMcpTools(WorkflowRunQueryService queryService, ObjectMapper objectMapper) {
        this.queryService = queryService;
        this.objectMapper = objectMapper;
    }

    /** The tool specifications the server registers. */
    public List<McpStatelessServerFeatures.SyncToolSpecification> specifications() {
        return List.of(
                tool(LIST_RUNS, """
                        List workflow runs, newest first, filtered like the Workflow runs page. Compact rows: \
                        ids, labels, token/tool counters, times (ms), warnings, error summary.""",
                        """
                        {"type":"object","properties":{
                          "runId":{"type":"integer"},
                          "project":{"type":"string","description":"owner/name"},
                          "number":{"type":"integer","description":"PR or issue number"},
                          "type":{"type":"string","description":"workflow key, e.g. agentic-review"},
                          "bot":{"type":"integer","description":"bot id"},
                          "state":{"type":"string","enum":["QUEUED","RUNNING","SUCCEEDED","ERROR"]},
                          "warnings":{"type":"boolean","description":"only runs with round limit or truncated output"},
                          "failedCalls":{"type":"boolean","description":"only runs with a failed AI call"},
                          "from":{"type":"string","description":"started at/after, local date-time 2026-12-01T00:00"},
                          "to":{"type":"string","description":"started before, local date-time"},
                          "tz":{"type":"string","description":"IANA zone for from/to; default server zone"},
                          "page":{"type":"integer","minimum":1,"default":1},
                          "size":{"type":"integer","minimum":1,"maximum":100,"default":20},
                          "dir":{"type":"string","enum":["desc","asc"],"default":"desc"}}}""",
                        this::listRuns),
                tool(GET_RUN, """
                        One run's totals plus its AI interactions (rounds/attempts) with their tool calls \
                        as ids and summaries. No bodies.""",
                        """
                        {"type":"object","properties":{"runId":{"type":"integer"}},"required":["runId"]}""",
                        this::getRun),
                tool(LIST_TOOL_CALLS, """
                        Tool calls of one run with their arguments, paged. Arguments are cut at \
                        argumentsLimit (truncated + length tell what is left). Results are not recorded; \
                        they are in the next interaction's raw request.""",
                        """
                        {"type":"object","properties":{
                          "runId":{"type":"integer"},
                          "page":{"type":"integer","minimum":1,"default":1},
                          "size":{"type":"integer","minimum":1,"maximum":100,"default":20},
                          "argumentsOffset":{"type":"integer","minimum":0,"default":0},
                          "argumentsLimit":{"type":"integer","minimum":0,"maximum":65535,"default":2000}},
                         "required":["runId"]}""",
                        this::listToolCalls),
                tool(GET_PAYLOAD, """
                        Raw request or response JSON of one AI interaction, read in pages of offset/limit. \
                        Needs ai-usage.raw-payloads-enabled.""",
                        """
                        {"type":"object","properties":{
                          "interactionId":{"type":"integer"},
                          "part":{"type":"string","enum":["request","response"]},
                          "offset":{"type":"integer","minimum":0,"default":0},
                          "limit":{"type":"integer","minimum":1,"maximum":200000,"default":20000}},
                         "required":["interactionId","part"]}""",
                        this::getPayload));
    }

    private McpStatelessServerFeatures.SyncToolSpecification tool(String name, String description, String schema,
                                                                  Function<Map<String, Object>, Object> handler) {
        McpSchema.Tool tool = McpSchema.Tool.builder()
                .name(name)
                .description(description)
                .inputSchema(mcpJsonMapper, schema)
                .annotations(READ_ONLY)
                .build();
        return McpStatelessServerFeatures.SyncToolSpecification.builder()
                .tool(tool)
                .callHandler((_, request) -> call(name, handler, request.arguments()))
                .build();
    }

    /** Runs a tool; a refused argument or a missing item becomes an error result naming the cause. */
    McpSchema.CallToolResult call(String name, Function<Map<String, Object>, Object> handler,
                                  Map<String, Object> arguments) {
        try {
            return McpSchema.CallToolResult.builder()
                    .addTextContent(objectMapper.writeValueAsString(handler.apply(arguments)))
                    .isError(false)
                    .build();
        } catch (IllegalArgumentException e) {
            return error(e.getMessage());
        } catch (RuntimeException e) {
            log.warn("MCP tool {} failed", name, e);
            return error("internal error: " + e.getClass().getSimpleName());
        }
    }

    private static McpSchema.CallToolResult error(String message) {
        return McpSchema.CallToolResult.builder().addTextContent(message).isError(true).build();
    }

    // ------------------------------------------------------------------ list_workflow_runs

    Object listRuns(Map<String, Object> values) {
        ToolArguments arguments = ToolArguments.of(values, LIST_RUNS_ARGUMENTS);
        WorkflowRunFilterForm form = new WorkflowRunFilterForm();
        form.setRunId(arguments.number("runId"));
        form.setProject(arguments.string("project"));
        form.setNumber(arguments.number("number"));
        form.setType(arguments.string("type"));
        form.setBot(arguments.number("bot"));
        form.setState(arguments.string("state"));
        form.setWarnings(arguments.flag("warnings"));
        form.setFailedCalls(arguments.flag("failedCalls"));
        form.setFrom(arguments.string("from"));
        form.setTo(arguments.string("to"));
        form.setTz(arguments.string("tz"));
        form.setPage(arguments.bounded("page", 1, 1, Integer.MAX_VALUE));
        // Larger sizes are clamped, as on the page; the response states the size used.
        form.setSize(Math.min(arguments.bounded("size", WorkflowRunQueryService.PAGE_SIZE, 1, Integer.MAX_VALUE),
                WorkflowRunQueryService.MAX_PAGE_SIZE));
        String dir = arguments.string("dir");
        if (dir != null) {
            form.setDir(dir);
        }
        List<String> invalid = form.invalidParameters();
        if (!invalid.isEmpty()) {
            throw new IllegalArgumentException(String.join("; ", invalid));
        }
        Page<RunView> runs = queryService.findRuns(form.toFilter(), form.getPage() - 1, form.getSize(),
                form.isAscending());
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("page", form.getPage());
        result.put("size", runs.getSize());
        result.put("totalPages", runs.getTotalPages());
        result.put("totalRuns", runs.getTotalElements());
        result.put("runs", runs.getContent().stream().map(UsageMcpTools::runRow).toList());
        return result;
    }

    static Map<String, Object> runRow(RunView view) {
        WorkflowRun run = view.run();
        Map<String, Object> row = new LinkedHashMap<>();
        put(row, "id", run.getId());
        put(row, "type", run.getWorkflowType());
        put(row, "state", run.getState());
        put(row, "botId", run.getBotId());
        put(row, "bot", run.getBotName());
        put(row, "project", run.getRepoOwner() == null ? null : run.getRepoOwner() + "/" + run.getRepoName());
        put(row, "trigger", run.getTriggerKind());
        put(row, "number", run.getTriggerNumber());
        put(row, "started", run.getStartedAt());
        put(row, "ended", run.getEndedAt());
        row.put("durationMs", view.durationMs());
        if (view.queuedMs() > 0) {
            row.put("queuedMs", view.queuedMs());
        }
        row.put("rounds", view.rounds());
        row.put("inputTokens", view.inputTokens());
        row.put("outputTokens", view.outputTokens());
        row.put("cacheWriteTokens", view.cacheCreationInputTokens());
        row.put("cacheReadTokens", view.cacheReadInputTokens());
        row.put("modelMs", view.modelTimeMs());
        row.put("toolCalls", view.toolCalls());
        row.put("failedToolCalls", view.failedToolCalls());
        row.put("toolMs", view.toolTimeMs());
        if (run.isRoundLimitReached()) {
            row.put("roundLimitReached", true);
        }
        if (view.outputTruncated()) {
            row.put("outputTruncated", true);
        }
        put(row, "error", summary(run.getErrorMessage()));
        return row;
    }

    // ------------------------------------------------------------------ get_workflow_run

    Object getRun(Map<String, Object> values) {
        ToolArguments arguments = ToolArguments.of(values, Set.of("runId"));
        RunView view = findRun(arguments.requiredNumber("runId"));
        Map<Long, List<ToolCallRow>> callsByInteraction = queryService.toolCallRowsOfRun(view.run().getId()).stream()
                .collect(Collectors.groupingBy(ToolCallRow::interactionId, LinkedHashMap::new, Collectors.toList()));
        Map<String, Object> result = runRow(view);
        result.put("rawPayloads", queryService.rawPayloadsEnabled());
        result.put("interactions", view.attempts().stream()
                .map(attempt -> interactionRow(attempt, callsByInteraction.getOrDefault(attempt.row().id(), List.of())))
                .toList());
        return result;
    }

    private RunView findRun(long runId) {
        WorkflowRunFilter filter = new WorkflowRunFilter(runId, null, null, null, null, null, false, false, null, null);
        return queryService.findRuns(filter, 0, 1, false).getContent().stream().findFirst()
                .orElseThrow(() -> new IllegalArgumentException("runId: no workflow run " + runId));
    }

    private static Map<String, Object> interactionRow(AttemptView attempt, List<ToolCallRow> calls) {
        InteractionRow interaction = attempt.row();
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", interaction.id());
        row.put("round", interaction.roundNumber());
        row.put("attempt", interaction.attempt());
        put(row, "integration", interaction.aiIntegrationName());
        put(row, "status", interaction.status());
        put(row, "started", interaction.startedAt());
        put(row, "modelMs", interaction.durationMs());
        put(row, "stopReason", interaction.stopReason());
        row.put("inputTokens", interaction.inputTokens());
        row.put("outputTokens", interaction.outputTokens());
        row.put("cacheWriteTokens", interaction.cacheCreationInputTokens());
        row.put("cacheReadTokens", interaction.cacheReadInputTokens());
        put(row, "error", summary(interaction.errorMessage()));
        if (!calls.isEmpty()) {
            row.put("toolCalls", calls.stream().map(call -> {
                Map<String, Object> summary = new LinkedHashMap<>();
                summary.put("id", call.id());
                summary.put("tool", call.toolName());
                summary.put("source", call.source());
                summary.put("ok", call.success());
                summary.put("ms", call.durationMs());
                put(summary, "error", summary(call.errorMessage()));
                return summary;
            }).toList());
        }
        return row;
    }

    // ------------------------------------------------------------------ list_run_tool_calls

    Object listToolCalls(Map<String, Object> values) {
        ToolArguments arguments = ToolArguments.of(values,
                Set.of("runId", "page", "size", "argumentsOffset", "argumentsLimit"));
        long runId = findRun(arguments.requiredNumber("runId")).run().getId();
        int page = arguments.bounded("page", 1, 1, Integer.MAX_VALUE);
        int size = arguments.bounded("size", WorkflowRunQueryService.PAGE_SIZE, 1, WorkflowRunQueryService.MAX_PAGE_SIZE);
        int argumentsOffset = arguments.bounded("argumentsOffset", 0, 0, Integer.MAX_VALUE);
        int argumentsLimit = arguments.bounded("argumentsLimit", DEFAULT_ARGUMENTS_LIMIT, 0, MAX_ARGUMENTS_LIMIT);
        Page<AiToolCall> calls = queryService.toolCallsOfRun(runId, page - 1, size);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("runId", runId);
        result.put("page", page);
        result.put("size", calls.getSize());
        result.put("totalPages", calls.getTotalPages());
        result.put("totalCalls", calls.getTotalElements());
        result.put("calls", calls.getContent().stream().map(call -> {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", call.getId());
            row.put("interactionId", call.getInteraction().getId());
            row.put("sequence", call.getSequence());
            row.put("tool", call.getToolName());
            row.put("source", call.getSource());
            row.put("ok", call.isSuccess());
            row.put("ms", call.getDurationMs());
            put(row, "error", call.getErrorMessage());
            if (argumentsLimit > 0 || call.getArguments() == null) {
                row.put("arguments", Slice.of(call.getArguments(), argumentsOffset, argumentsLimit).toMap("content"));
            } else {
                row.put("arguments", Map.of("length", call.getArguments().length()));
            }
            return row;
        }).toList());
        return result;
    }

    // ------------------------------------------------------------------ get_interaction_payload

    Object getPayload(Map<String, Object> values) {
        ToolArguments arguments = ToolArguments.of(values, Set.of("interactionId", "part", "offset", "limit"));
        long interactionId = arguments.requiredNumber("interactionId");
        String part = arguments.string("part");
        if (!"request".equals(part) && !"response".equals(part)) {
            throw new IllegalArgumentException("part: expected request or response, got " + part);
        }
        int offset = arguments.bounded("offset", 0, 0, Integer.MAX_VALUE);
        int limit = arguments.bounded("limit", DEFAULT_PAYLOAD_LIMIT, 1, MAX_PAYLOAD_LIMIT);
        if (!queryService.rawPayloadsEnabled()) {
            throw new IllegalArgumentException("rawPayloadsDisabled: raw AI payloads are not captured or shown. "
                    + "Set ai-usage.raw-payloads-enabled=true (env AI_USAGE_RAW_PAYLOADS_ENABLED) and restart; "
                    + "only interactions recorded afterwards have payloads.");
        }
        InteractionRow interaction = queryService.interaction(interactionId)
                .orElseThrow(() -> new IllegalArgumentException("interactionId: no interaction " + interactionId));
        Optional<AiUsageRawPayload> payload = queryService.rawPayload(interactionId);
        String text = payload.map(raw -> "request".equals(part) ? raw.rawRequest() : raw.rawResponse()).orElse(null);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("interactionId", interactionId);
        result.put("runId", interaction.runId());
        result.put("part", part);
        if (text == null) {
            result.put("captured", false);
            return result;
        }
        int max = queryService.maxRawPayloadLength();
        // Cut payloads carry no marker, so reaching the configured length is the only sign of a cut.
        if (max > 0 && text.length() >= max) {
            result.put("cutAtCapture", true);
            result.put("captureLimit", max);
        }
        result.putAll(Slice.of(text, offset, limit).toMap("content"));
        return result;
    }

    // ------------------------------------------------------------------ helpers

    /** {@code limit} characters of a text from {@code offset}, with what a caller needs to read on. */
    record Slice(String content, int length, int offset, boolean truncated) {

        static Slice of(String text, int offset, int limit) {
            if (text == null) {
                return new Slice(null, 0, 0, false);
            }
            int from = Math.min(offset, text.length());
            int to = (int) Math.min((long) from + limit, text.length());
            return new Slice(text.substring(from, to), text.length(), from, to < text.length());
        }

        Map<String, Object> toMap(String contentKey) {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("length", length);
            if (content == null) {
                return map;
            }
            map.put("offset", offset);
            map.put("returned", content.length());
            if (truncated) {
                map.put("truncated", true);
                map.put("nextOffset", offset + content.length());
            }
            map.put(contentKey, content);
            return map;
        }
    }

    private static String summary(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        String firstLine = text.strip().lines().findFirst().orElse("");
        return TextSupport.abbreviate(firstLine, SUMMARY_LENGTH);
    }

    private static void put(Map<String, Object> map, String key, Object value) {
        if (value != null) {
            map.put(key, value instanceof Instant instant ? instant.toString() : value);
        }
    }
}
