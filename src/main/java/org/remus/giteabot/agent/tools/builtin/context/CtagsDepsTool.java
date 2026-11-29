package org.remus.giteabot.agent.tools.builtin.context;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.remus.giteabot.agent.tools.builtin.ToolCommandRunner;
import org.remus.giteabot.agent.tools.builtin.ToolOutput;
import org.remus.giteabot.agent.tools.builtin.WorkspaceTool;
import org.remus.giteabot.agent.validation.ToolResult;
import org.remus.giteabot.agent.validation.Workspace;
import org.springframework.stereotype.Component;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** {@code ctags-deps <path>}: the imports/includes and the declared namespace of one file, as compact JSON. */
@Slf4j
@Component
@RequiredArgsConstructor
public class CtagsDepsTool implements WorkspaceTool {

    private final ToolCommandRunner commandRunner;

    @Override
    public Set<String> names() {
        return Set.of("ctags-deps");
    }

    @Override
    public ToolResult execute(Workspace workspace, List<String> arguments) throws IOException {
        if (arguments == null || arguments.isEmpty()) {
            return new ToolResult(false, -1, "", "ctags-deps requires a file path");
        }
        Path workspaceDir = workspace.path();
        String relativePath = arguments.getFirst();
        Path filePath = workspace.resolve(relativePath);
        if (!Files.isRegularFile(filePath)) {
            return new ToolResult(false, 1, "", "File not found: " + relativePath);
        }

        // --extras=+r includes reference tags (imports, includes), which are
        // essential for dependency extraction. Without it, ctags omits import/
        // include statements entirely.
        // Java-side post-filtering in formatCtagsDependencies() selects the
        // tags we care about by examining the "extras" and "kind" fields.
        ToolResult raw = commandRunner.run(workspaceDir, "ctags", "--output-format=json",
                "--extras=+r", "--fields=+k",
                filePath.toAbsolutePath().toString());
        if (!raw.success()) {
            log.warn("Error executing ctags-deps tool: {}", raw.output());
            return raw;
        }

        String json = formatCtagsDependencies(new File(relativePath).getName(), raw.output());
        return ToolOutput.result(true, 0, json, raw.outputTruncated());
    }

    /**
     * Parses ctags JSON lines into a compact JSON dependency map.
     * Extracts imports/includes and namespace/package declarations.
     */
    static String formatCtagsDependencies(String fileName, String ctagsJsonOutput) {
        List<String> deps = new ArrayList<>();
        String namespace = null;

        if (ctagsJsonOutput != null && !ctagsJsonOutput.isBlank()) {
            for (String line : ctagsJsonOutput.split("\n")) {
                line = line.strip();
                if (line.isEmpty()) continue;
                String name = CtagsJson.field(line, "name");
                String kind = CtagsJson.field(line, "kind");
                if (name == null || kind == null) continue;
                String kindLower = kind.toLowerCase();
                // ctags tags imports/includes with extras=reference.
                // This is the reliable cross-language signal — the kind
                // letter alone is ambiguous (e.g. Java emits kind=package
                // for both "package com.foo" and "import com.foo.Bar").
                String extras = CtagsJson.field(line, "extras");
                boolean isReference = extras != null && extras.contains("reference");
                if (isReference) {
                    deps.add(name);
                } else if ("namespace".equals(kindLower) || "package".equals(kindLower)
                        || "module".equals(kindLower)) {
                    if (namespace == null) {
                        namespace = name;
                    }
                }
            }
        }

        // Compact single-line JSON (not pretty-printed — the AI doesn't care)
        StringBuilder json = new StringBuilder();
        json.append("{\"file\":\"").append(escapeJson(fileName)).append("\"");
        json.append(",\"declared_namespace_or_package\":\"").append(
                namespace != null ? escapeJson(namespace) : "none").append("\"");
        json.append(",\"dependencies\":[");
        for (int i = 0; i < deps.size(); i++) {
            if (i > 0) json.append(",");
            json.append("\"").append(escapeJson(deps.get(i))).append("\"");
        }
        json.append("]}");
        return json.toString();
    }

    private static String escapeJson(String s) {
        StringBuilder sb = new StringBuilder(s.length() + 4);
        for (char c : s.toCharArray()) {
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> sb.append(c);
            }
        }
        return sb.toString();
    }
}
