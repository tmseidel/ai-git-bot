package org.remus.giteabot.agent.tools;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Small DSL for the JSON schemas advertised via the AI provider's native function-calling API.
 * Holds no tool knowledge of its own — {@link BuiltinToolDefinitions} uses it to declare schemas.
 */
final class ToolSchemas {

    private static final ObjectMapper JSON = new ObjectMapper();

    private ToolSchemas() {
    }

    /** Schema for tools that accept a free positional argument vector. */
    static ObjectNode varargsSchema() {
        ObjectNode root = JSON.createObjectNode();
        root.put("type", "object");
        ObjectNode props = root.putObject("properties");
        ObjectNode args = props.putObject("args");
        args.put("type", "array");
        args.put("description",
                "Positional CLI arguments, one element per token. Pass an empty array for no args.");
        args.putObject("items").put("type", "string");
        root.putArray("required").add("args");
        return root;
    }

    /** Object schema assembled from {@link #prop}, {@link #arrayProp} and {@link #required} parts. */
    static ObjectNode objectSchema(Object... parts) {
        ObjectNode root = newObjectSchema();
        ObjectNode props = root.putObject("properties");
        List<String> req = new ArrayList<>();
        for (Object part : parts) {
            if (part instanceof Prop(String name, String type, String description)) {
                ObjectNode node = props.putObject(name);
                node.put("type", type);
                if (description != null) {
                    node.put("description", description);
                }
            } else if (part instanceof ArrayProp(String name, String description)) {
                ObjectNode node = props.putObject(name);
                node.put("type", "array");
                if (description != null) {
                    node.put("description", description);
                }
                node.putObject("items").put("type", "string");
            } else if (part instanceof Required(String[] names)) {
                Collections.addAll(req, names);
            }
        }
        if (!req.isEmpty()) {
            var arr = root.putArray("required");
            req.forEach(arr::add);
        }
        return root;
    }

    /** A bare {@code {"type": "object"}} node, to be filled in by the caller. */
    static ObjectNode newObjectSchema() {
        ObjectNode root = JSON.createObjectNode();
        root.put("type", "object");
        return root;
    }

    /** Converts an MCP tool's input schema; a missing one becomes a bare object schema. */
    static JsonNode fromMap(Map<String, Object> schema) {
        return (schema == null || schema.isEmpty()) ? newObjectSchema() : JSON.valueToTree(schema);
    }

    static void putString(ObjectNode properties, String name, String description) {
        properties.putObject(name).put("type", "string").put("description", description);
    }

    static Prop prop(String name, String type, String description) {
        return new Prop(name, type, description);
    }

    static ArrayProp arrayProp(String name, String description) {
        return new ArrayProp(name, description);
    }

    static Required required(String... names) {
        return new Required(names);
    }

    record Prop(String name, String type, String description) { }
    record ArrayProp(String name, String description) { }
    record Required(String[] names) { }
}
