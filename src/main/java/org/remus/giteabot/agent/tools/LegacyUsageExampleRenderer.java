package org.remus.giteabot.agent.tools;

import org.remus.giteabot.util.JsonNodes;
import tools.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Renders the legacy (JSON-in-text) tool-call example of a tool from its native schema.
 */
final class LegacyUsageExampleRenderer {

    private LegacyUsageExampleRenderer() {
    }

    /**
     * Object-schema tools produce positional {@code args} with one {@code "<propertyName>"}
     * placeholder per declared property (required first, then optional, preserving insertion
     * order). Vararg tools (and validation tools, which are vararg by construction) produce
     * {@code ["<arg>", "..."]}. A {@code null} schema falls back to the vararg placeholder.
     */
    static String render(String name, JsonNode schema) {
        return "{\"id\": \"<uuid>\", \"tool\": \"" + name + "\", \"args\": " + renderArgs(schema) + "}";
    }

    private static String renderArgs(JsonNode schema) {
        if (schema == null) {
            return "[\"<arg>\", \"...\"]";
        }
        JsonNode properties = schema.get("properties");
        if (properties == null || properties.isEmpty()) {
            return "[]";
        }
        // Varargs shape: a single `args` array property.
        if (properties.size() == 1 && properties.get("args") != null
                && "array".equals(JsonNodes.textOrNull(properties.get("args"), "type"))) {
            return "[\"<arg>\", \"...\"]";
        }
        // Object schema: emit positional placeholders. Required properties first
        // (in schema order), then any remaining optional properties.
        List<String> ordered = new ArrayList<>();
        JsonNode requiredNode = schema.get("required");
        if (requiredNode != null && requiredNode.isArray()) {
            for (JsonNode req : requiredNode) {
                String reqName = req.asString();
                if (reqName != null && properties.get(reqName) != null) {
                    ordered.add(reqName);
                }
            }
        }
        for (Map.Entry<String, JsonNode> prop : properties.properties()) {
            if (!ordered.contains(prop.getKey())) {
                ordered.add(prop.getKey());
            }
        }
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < ordered.size(); i++) {
            if (i > 0) sb.append(", ");
            sb.append('"').append('<').append(ordered.get(i)).append('>').append('"');
        }
        return sb.append(']').toString();
    }
}
