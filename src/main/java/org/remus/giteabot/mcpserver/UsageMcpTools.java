package org.remus.giteabot.mcpserver;

import io.modelcontextprotocol.server.McpStatelessServerFeatures;
import io.modelcontextprotocol.spec.McpSchema;
import jakarta.validation.Validator;
import lombok.extern.slf4j.Slf4j;
import org.remus.giteabot.aiusage.entity.AiToolCall;
import org.remus.giteabot.aiusage.model.InteractionRow;
import org.remus.giteabot.aiusage.model.ToolCallRow;
import org.remus.giteabot.mcpserver.model.InteractionPayload;
import org.remus.giteabot.mcpserver.model.InteractionPayloadArguments;
import org.remus.giteabot.mcpserver.model.InteractionSummary;
import org.remus.giteabot.mcpserver.model.ListRunsArguments;
import org.remus.giteabot.mcpserver.model.PayloadPart;
import org.remus.giteabot.mcpserver.model.RunArguments;
import org.remus.giteabot.mcpserver.model.RunDetails;
import org.remus.giteabot.mcpserver.model.RunPage;
import org.remus.giteabot.mcpserver.model.RunSummary;
import org.remus.giteabot.mcpserver.model.RunToolCallsArguments;
import org.remus.giteabot.mcpserver.model.ToolCallDetails;
import org.remus.giteabot.mcpserver.model.ToolCallPage;
import org.remus.giteabot.mcpserver.model.ToolCallSummary;
import org.remus.giteabot.util.RecordJsonSchema;
import org.remus.giteabot.workflowrun.WorkflowRunQueryService;
import org.remus.giteabot.workflowrun.model.RunView;
import org.remus.giteabot.workflowrun.model.WorkflowRunFilter;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * The tools of the MCP server for workflow-run data: runs, filtered like the Workflow runs page,
 * and on request one run's interactions, tool calls and raw payloads. Everything is read through
 * {@link WorkflowRunQueryService}; no tool changes anything.
 *
 * <p>Each tool is typed: its arguments are a record in {@code mcpserver.model}, from which the
 * input schema is generated ({@link RecordJsonSchema}) and to which a call's arguments are bound
 * ({@link ToolArgumentReader}); its result is a record serialized as compact JSON for an agent's
 * context window. List results carry counters and one-line summaries only, bodies (tool arguments,
 * raw payloads) come from the single-item tools in windows of {@code offset}/{@code limit}, and
 * absent or {@code false} values are left out.</p>
 */
@Slf4j
@Component
public class UsageMcpTools {

    static final String LIST_RUNS = "list_workflow_runs";
    static final String GET_RUN = "get_workflow_run";
    static final String LIST_TOOL_CALLS = "list_run_tool_calls";
    static final String GET_PAYLOAD = "get_interaction_payload";

    private static final McpSchema.ToolAnnotations READ_ONLY =
            new McpSchema.ToolAnnotations(null, true, false, true, false, null);

    private final WorkflowRunQueryService queryService;
    private final ObjectMapper objectMapper;
    private final ToolArgumentReader argumentReader;

    public UsageMcpTools(WorkflowRunQueryService queryService, ObjectMapper objectMapper, Validator validator) {
        this.queryService = queryService;
        this.objectMapper = objectMapper;
        this.argumentReader = new ToolArgumentReader(objectMapper, validator);
    }

    /** The tool specifications the server registers. */
    public List<McpStatelessServerFeatures.SyncToolSpecification> specifications() {
        return List.of(
                tool(LIST_RUNS, """
                        List workflow runs, newest first, filtered like the Workflow runs page. Compact rows: \
                        ids, labels, token/tool counters, times (ms), warnings, error summary.""",
                        ListRunsArguments.class, this::listRuns),
                tool(GET_RUN, """
                        One run's totals plus its AI interactions (rounds/attempts) with their tool calls \
                        as ids and summaries. No bodies.""",
                        RunArguments.class, this::getRun),
                tool(LIST_TOOL_CALLS, """
                        Tool calls of one run with their arguments, paged. Arguments are cut at \
                        argumentsLimit (truncated + length tell what is left). Results are not recorded; \
                        they are in the next interaction's raw request.""",
                        RunToolCallsArguments.class, this::listToolCalls),
                tool(GET_PAYLOAD, """
                        Raw request or response JSON of one AI interaction, read in windows of offset/limit. \
                        Needs ai-usage.raw-payloads-enabled.""",
                        InteractionPayloadArguments.class, this::getPayload));
    }

    private <A extends Record> McpStatelessServerFeatures.SyncToolSpecification tool(
            String name, String description, Class<A> argumentsType, Function<A, ?> handler) {
        RecordJsonSchema.ObjectSchema schema = RecordJsonSchema.of(argumentsType);
        McpSchema.Tool tool = McpSchema.Tool.builder()
                .name(name)
                .description(description)
                .inputSchema(new McpSchema.JsonSchema("object", new LinkedHashMap<>(schema.properties()),
                        schema.required(), false, null, null))
                .annotations(READ_ONLY)
                .build();
        return McpStatelessServerFeatures.SyncToolSpecification.builder()
                .tool(tool)
                .callHandler((_, request) -> call(name,
                        () -> handler.apply(argumentReader.read(request.arguments(), argumentsType, schema))))
                .build();
    }

    /** Runs a tool; a refused argument or a missing item becomes an error result naming the cause. */
    private McpSchema.CallToolResult call(String name, Supplier<?> invocation) {
        try {
            return McpSchema.CallToolResult.builder()
                    .addTextContent(objectMapper.writeValueAsString(invocation.get()))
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

    RunPage listRuns(ListRunsArguments arguments) {
        Page<RunView> runs = queryService.findRuns(arguments.toFilter(), arguments.page() - 1, arguments.size(),
                arguments.dir() == Sort.Direction.ASC);
        return new RunPage(arguments.page(), runs.getSize(), runs.getTotalPages(), runs.getTotalElements(),
                runs.getContent().stream().map(RunSummary::of).toList());
    }

    RunDetails getRun(RunArguments arguments) {
        RunView view = findRun(arguments.runId());
        Map<Long, List<ToolCallSummary>> callsByInteraction = queryService.toolCallRowsOfRun(view.run().getId())
                .stream()
                .collect(Collectors.groupingBy(ToolCallRow::interactionId, LinkedHashMap::new,
                        Collectors.mapping(ToolCallSummary::of, Collectors.toList())));
        List<InteractionSummary> interactions = view.attempts().stream()
                .map(attempt -> InteractionSummary.of(attempt.row(),
                        callsByInteraction.getOrDefault(attempt.row().id(), List.of())))
                .toList();
        return new RunDetails(RunSummary.of(view), queryService.rawPayloadsEnabled(), interactions);
    }

    ToolCallPage listToolCalls(RunToolCallsArguments arguments) {
        long runId = findRun(arguments.runId()).run().getId();
        Page<AiToolCall> calls = queryService.toolCallsOfRun(runId, arguments.page() - 1, arguments.size());
        return new ToolCallPage(runId, arguments.page(), calls.getSize(), calls.getTotalPages(),
                calls.getTotalElements(), calls.getContent().stream()
                .map(call -> ToolCallDetails.of(call, arguments.argumentsOffset(), arguments.argumentsLimit()))
                .toList());
    }

    InteractionPayload getPayload(InteractionPayloadArguments arguments) {
        if (!queryService.rawPayloadsEnabled()) {
            throw new IllegalArgumentException("rawPayloadsDisabled: raw AI payloads are not captured or shown. "
                    + "Set ai-usage.raw-payloads-enabled=true (env AI_USAGE_RAW_PAYLOADS_ENABLED) and restart; "
                    + "only interactions recorded afterwards have payloads.");
        }
        long interactionId = arguments.interactionId();
        InteractionRow interaction = queryService.interaction(interactionId)
                .orElseThrow(() -> new IllegalArgumentException("interactionId: no interaction " + interactionId));
        String text = queryService.rawPayload(interactionId)
                .map(raw -> arguments.part() == PayloadPart.REQUEST ? raw.rawRequest() : raw.rawResponse())
                .orElse(null);
        if (text == null) {
            return InteractionPayload.notCaptured(interactionId, interaction.runId(), arguments.part());
        }
        return InteractionPayload.of(interactionId, interaction.runId(), arguments.part(), text,
                queryService.maxRawPayloadLength(), arguments.offset(), arguments.limit());
    }

    private RunView findRun(long runId) {
        WorkflowRunFilter filter = new WorkflowRunFilter(runId, null, null, null, null, null, false, false, null, null);
        return queryService.findRuns(filter, 0, 1, false).getContent().stream().findFirst()
                .orElseThrow(() -> new IllegalArgumentException("runId: no workflow run " + runId));
    }
}
