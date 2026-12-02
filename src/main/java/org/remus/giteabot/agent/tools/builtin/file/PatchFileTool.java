package org.remus.giteabot.agent.tools.builtin.file;

import lombok.extern.slf4j.Slf4j;
import org.remus.giteabot.agent.tools.builtin.WorkspaceTool;
import org.remus.giteabot.agent.validation.Workspace;
import org.remus.giteabot.agent.validation.model.ToolResult;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

/**
 * {@code patch-file <path> <search-text> <replacement-text>}: replaces the one place the search text
 * matches. The matching itself, with its tolerance for line endings and whitespace, is
 * {@link PatchMatcher}.
 */
@Slf4j
@Component
public class PatchFileTool implements WorkspaceTool {

    @Override
    public Set<String> names() {
        return Set.of("patch-file");
    }

    @Override
    public ToolResult execute(Workspace workspace, List<String> arguments) throws IOException {
        if (arguments == null || arguments.size() < 3) {
            return new ToolResult(false, -1, "",
                    "patch-file requires three arguments: <path> <search-text> <replacement-text>");
        }
        String relativePath    = arguments.get(0);
        String searchText      = arguments.get(1);
        String replacementText = arguments.get(2);
        Path filePath = workspace.resolve(relativePath);
        if (!Files.isRegularFile(filePath)) {
            return new ToolResult(false, 1, "", "patch-file: file not found: " + relativePath);
        }
        String originalContent = Files.readString(filePath, StandardCharsets.UTF_8);
        PatchMatcher.Attempt attempt = PatchMatcher.tryPatch(originalContent, searchText, replacementText);
        return switch (attempt.status()) {
            case OK -> {
                Files.writeString(filePath, attempt.newContent(), StandardCharsets.UTF_8);
                log.info("patch-file: patched {} ({})", relativePath, attempt.matchTier());
                String hint = attempt.matchTier() == PatchMatcher.MatchTier.EXACT
                        ? ""
                        : " (matched via " + attempt.matchTier().label()
                                + " — line endings/trailing whitespace normalized)";
                yield new ToolResult(true, 0, "File patched: " + relativePath + hint, "");
            }
            case NOT_FOUND -> {
                // The reason otherwise only reaches the model, so an operator reading the log
                // could not tell which call failed. The search text itself stays at DEBUG:
                // it is repository content.
                log.info("patch-file: failed {} (NOT_FOUND)", relativePath);
                log.debug("patch-file: NOT_FOUND {}: search text starts with '{}'",
                        relativePath, firstLineOf(searchText));
                yield new ToolResult(false, 1, "",
                        "patch-file: search text not found in file: " + relativePath
                                + ". The search was tried as-is, with normalized line endings, "
                                + "and with whitespace-tolerant matching. Use `cat` to inspect "
                                + "the exact current content first.");
            }
            case AMBIGUOUS -> {
                log.info("patch-file: failed {} (AMBIGUOUS, {} matching locations)",
                        relativePath, attempt.occurrences());
                yield new ToolResult(false, 1, "",
                        "patch-file: search text matches " + attempt.occurrences() + " locations in "
                                + relativePath + " — the replacement would be ambiguous. "
                                + "Provide a more specific search string that matches exactly once "
                                + "(use `cat` to identify a unique surrounding context).");
            }
            case NO_CHANGE -> {
                log.info("patch-file: failed {} (NO_CHANGE)", relativePath);
                yield new ToolResult(false, 1, "",
                        "patch-file produced no changes in " + relativePath
                                + ". The replacement is identical to the matched text.");
            }
        };
    }

    /** First line of {@code text}, cut to a length that is safe to put in a log line. */
    private static String firstLineOf(String text) {
        String line = text.lines().findFirst().orElse("");
        return line.length() > 120 ? line.substring(0, 120) + "..." : line;
    }
}
