package org.remus.giteabot.prworkflow;

import org.remus.giteabot.agent.loop.ToolingMode;
import org.remus.giteabot.ai.AiClient;
import org.remus.giteabot.ai.ToolDescriptor;
import tools.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Helpers shared by the lightweight PR-workflow agent runners ({@code E2eAgentRunner},
 * {@code UnitTestAgentRunner}, {@code ReadmeSyncAgentRunner}, {@code I18nCoverageAgentRunner}):
 * tooling-mode resolution and the conversion of model-supplied tool arguments into the named
 * argument maps their tool executors take.
 */
public final class WorkflowAgentRunnerSupport {

    private WorkflowAgentRunnerSupport() {
    }

    /**
     * The tooling mode of a runner: native function calling when the client supports it and the
     * runner advertises at least one tool, the legacy JSON envelope otherwise.
     */
    public static ToolingMode resolveMode(AiClient aiClient, List<ToolDescriptor> toolDescriptors) {
        return ToolingMode.resolve(
                ToolingMode.NATIVE,
                aiClient != null && aiClient.supportsNativeTools(),
                !toolDescriptors.isEmpty());
    }

    /**
     * Builds an ordered list of argument-property names per tool, derived from each descriptor's
     * JSON schema. Required props come first (in declared schema order), then any remaining
     * optional props (also in declared order). Mirrors the convention used by
     * {@link org.remus.giteabot.agent.tools.ToolCatalog#legacyUsageExample(String)} so the
     * positional shape the model produces in the legacy envelope can be reversed back to a named
     * {@code Map<String, Object>}. Descriptors without a schema are skipped; a schema without
     * properties maps to an empty list.
     */
    public static Map<String, List<String>> buildArgOrderIndex(List<ToolDescriptor> descriptors) {
        Map<String, List<String>> out = new HashMap<>();
        for (ToolDescriptor d : descriptors) {
            JsonNode schema = d.jsonSchema();
            if (schema == null) {
                continue;
            }
            JsonNode properties = schema.get("properties");
            if (properties == null || !properties.isObject()) {
                out.put(d.name(), List.of());
                continue;
            }
            List<String> ordered = new ArrayList<>();
            JsonNode required = schema.get("required");
            if (required != null && required.isArray()) {
                for (JsonNode r : required) {
                    String n = r.isString() ? r.asString() : null;
                    if (n != null && properties.get(n) != null && !ordered.contains(n)) {
                        ordered.add(n);
                    }
                }
            }
            for (Map.Entry<String, JsonNode> p : properties.properties()) {
                if (!ordered.contains(p.getKey())) {
                    ordered.add(p.getKey());
                }
            }
            out.put(d.name(), List.copyOf(ordered));
        }
        return out;
    }

    /**
     * Flattens a model-supplied {@code args} JSON object of a native tool call into a plain
     * {@link Map} for a tool executor. Array values are preserved as {@code List}s;
     * numbers/booleans are unboxed to native Java types ({@code Long}, {@code Double},
     * {@code Boolean}) so the executors can consume them without further parsing. A missing,
     * null or non-object root yields an empty map.
     */
    public static Map<String, Object> extractArgs(JsonNode root) {
        Map<String, Object> out = new HashMap<>();
        if (root == null || root.isMissingNode() || root.isNull() || !root.isObject()) {
            return out;
        }
        for (Map.Entry<String, JsonNode> entry : root.properties()) {
            out.put(entry.getKey(), jsonToJava(entry.getValue()));
        }
        return out;
    }

    /**
     * Converts one JSON value of a tool argument into the Java type the tool executors take:
     * {@code String}, {@code Long}, {@code Double}, {@code Boolean}, {@code List} (elements
     * converted recursively) or {@code null}. A JSON object stays its JSON text: no workflow tool
     * declares an object-typed argument, and the executors read such a value through
     * {@code toString()} — a JSON string keeps it valid JSON (e.g. a locale file sent as an
     * object), where a {@code Map} would turn into {@code {key=value}}.
     */
    public static Object jsonToJava(JsonNode node) {
        if (node == null || node.isMissingNode() || node.isNull()) {
            return null;
        }
        if (node.isString()) {
            return node.asString();
        }
        if (node.isInt() || node.isLong()) {
            return node.asLong();
        }
        if (node.isDouble() || node.isFloat()) {
            return node.asDouble();
        }
        if (node.isBoolean()) {
            return node.asBoolean();
        }
        if (node.isArray()) {
            List<Object> list = new ArrayList<>(node.size());
            for (JsonNode child : node) {
                list.add(jsonToJava(child));
            }
            return list;
        }
        return node.toString();
    }
}
