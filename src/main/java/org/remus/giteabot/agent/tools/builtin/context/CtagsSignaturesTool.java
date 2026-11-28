package org.remus.giteabot.agent.tools.builtin.context;

import lombok.RequiredArgsConstructor;
import org.remus.giteabot.agent.tools.builtin.ToolCommandRunner;
import org.remus.giteabot.agent.tools.builtin.ToolOutput;
import org.remus.giteabot.agent.tools.builtin.WorkspaceTool;
import org.remus.giteabot.agent.validation.ToolResult;
import org.remus.giteabot.agent.validation.Workspace;
import org.remus.giteabot.util.NumberSupport;
import org.springframework.stereotype.Component;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** {@code ctags-signatures <path> [limit]}: the classes and methods of one file as pseudo-code signatures. */
@Component
@RequiredArgsConstructor
public class CtagsSignaturesTool implements WorkspaceTool {

    private static final int DEFAULT_CTAGS_SIGNATURES_LIMIT = 100;
    private static final int MAX_CTAGS_SIGNATURES_LIMIT = 500;

    private final ToolCommandRunner commandRunner;

    @Override
    public Set<String> names() {
        return Set.of("ctags-signatures");
    }

    @Override
    public ToolResult execute(Workspace workspace, List<String> arguments) throws IOException {
        if (arguments == null || arguments.isEmpty()) {
            return new ToolResult(false, -1, "", "ctags-signatures requires a file path");
        }
        Path workspaceDir = workspace.path();
        String relativePath = arguments.getFirst();
        int limit = DEFAULT_CTAGS_SIGNATURES_LIMIT;
        if (arguments.size() > 1 && NumberSupport.isInteger(arguments.get(1))) {
            limit = Integer.parseInt(arguments.get(1));
        }
        limit = Math.clamp(limit, 1, MAX_CTAGS_SIGNATURES_LIMIT);

        Path filePath = workspace.resolve(relativePath);
        if (!Files.isRegularFile(filePath)) {
            return new ToolResult(false, 1, "", "File not found: " + relativePath);
        }

        ToolResult raw = commandRunner.run(workspaceDir, "ctags", "--output-format=json", "--fields=+neKz",
                filePath.toAbsolutePath().toString());
        if (!raw.success()) {
            return raw;
        }

        String formatted = formatCtagsSignatures(relativePath, raw.output(), limit);
        return ToolOutput.result(true, 0, formatted, raw.outputTruncated());
    }

    /**
     * Parses ctags JSON lines into a Markdown code block with pseudo-code signatures.
     * Filters to classes, interfaces, methods, functions, constructors, macros, namespaces.
     * Skips variables and local scopes to minimise context consumption.
     * <p>
     * Ctags 5.9 (Ubuntu Noble default) does not emit a distinct {@code constructor} kind —
     * constructors are tagged as {@code method}. We detect them by name equality with the
     * enclosing class. Ctags 6.x adds a native {@code constructor} kind which we also handle.
     */
    static String formatCtagsSignatures(String filePath, String ctagsJsonOutput, int limit) {
        if (ctagsJsonOutput == null || ctagsJsonOutput.isBlank()) {
            return "### `" + new File(filePath).getName() + "`\n```text\nNo classes or methods detected.\n```";
        }

        List<CtagsTag> tags = new ArrayList<>();
        for (String line : ctagsJsonOutput.split("\n")) {
            line = line.strip();
            if (line.isEmpty()) continue;
            CtagsTag tag = parseCtagsLine(line);
            if (tag != null) {
                tags.add(tag);
            }
        }

        String langMarker = languageMarker(filePath);
        StringBuilder sb = new StringBuilder();
        sb.append("### ").append(new File(filePath).getName()).append("\n");
        sb.append("```").append(langMarker).append("\n");

        int count = 0;
        for (CtagsTag tag : tags) {
            if (count >= limit) {
                sb.append("// ... (").append(tags.size() - count)
                        .append(" more signature(s) omitted)\n");
                break;
            }
            String rendered = renderCtagsTag(tag);
            if (rendered != null) {
                sb.append(rendered).append("\n");
                count++;
            }
        }

        if (count == 0) {
            sb.append("// No classes or methods detected in this file.\n");
        }
        sb.append("```");
        return sb.toString();
    }

    private record CtagsTag(String name, String kind, String signature, String scope, String scopeKind) {}

    private static CtagsTag parseCtagsLine(String jsonLine) {
        String name = CtagsJson.field(jsonLine, "name");
        String kind = CtagsJson.field(jsonLine, "kind");
        if (name == null || kind == null) return null;
        return new CtagsTag(name, kind,
                CtagsJson.field(jsonLine, "signature"),
                CtagsJson.field(jsonLine, "scope"),
                CtagsJson.field(jsonLine, "scopeKind"));
    }

    /**
     * Renders a single ctags tag as a pseudo-code declaration line.
     * Returns null for kinds we intentionally skip (variables, local scopes).
     */
    private static String renderCtagsTag(CtagsTag tag) {
        String indent = tag.scope() != null ? "  " : "";
        return switch (tag.kind().toLowerCase()) {
            case "c", "class" -> "class " + tag.name();
            case "i", "interface" -> "interface " + tag.name();
            case "namespace", "module" -> "namespace " + tag.name();
            case "f", "function" -> indent + "function " + tag.name()
                    + (tag.signature() != null ? tag.signature() : "()");
            case "constructor" -> indent + "constructor " + tag.name()
                    + (tag.signature() != null ? tag.signature() : "()");
            case "m", "method" -> {
                // ctags 5.9: constructors are tagged as "method" — detect by name == enclosing class
                if (tag.scope() != null && tag.name().equals(tag.scope())) {
                    yield indent + "constructor " + tag.scope()
                            + (tag.signature() != null ? tag.signature() : "()");
                }
                yield indent + "method " + tag.name()
                        + (tag.signature() != null ? tag.signature() : "()");
            }
            case "member" -> {
                // Python (and some other languages) emits "member" for class methods.
                // Render as a method when scoped inside a class; skip top-level members.
                if (tag.scope() != null) {
                    yield indent + "method " + tag.name()
                            + (tag.signature() != null ? tag.signature() : "()");
                }
                yield null;
            }
            case "macro" -> indent + "macro " + tag.name();
            default -> null;  // skip variables, enums, local scopes, etc.
        };
    }

    private static String languageMarker(String filePath) {
        String name = filePath.toLowerCase();
        if (name.endsWith(".py") || name.endsWith(".pyi")) return "python";
        if (name.endsWith(".ts") || name.endsWith(".tsx")) return "typescript";
        if (name.endsWith(".js") || name.endsWith(".jsx") || name.endsWith(".mjs") || name.endsWith(".cjs")) return "javascript";
        if (name.endsWith(".java")) return "java";
        if (name.endsWith(".cs")) return "csharp";
        if (name.endsWith(".c") || name.endsWith(".h")) return "c";
        if (name.endsWith(".cpp") || name.endsWith(".cc") || name.endsWith(".cxx") || name.endsWith(".hpp")) return "cpp";
        if (name.endsWith(".go")) return "go";
        if (name.endsWith(".rs")) return "rust";
        if (name.endsWith(".rb")) return "ruby";
        if (name.endsWith(".swift")) return "swift";
        if (name.endsWith(".kt") || name.endsWith(".kts")) return "kotlin";
        if (name.endsWith(".scala")) return "scala";
        return "text";
    }
}
