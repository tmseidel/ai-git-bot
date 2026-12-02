package org.remus.giteabot.agent.tools.builtin;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.remus.giteabot.agent.validation.model.ToolResult;
import org.remus.giteabot.config.AgentConfigProperties;
import org.remus.giteabot.util.ProcessSupport;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Runs an external command for a built-in tool: in the workspace directory, with a scrubbed
 * environment, the configured timeout and the shared output cap.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ToolCommandRunner {

    private final AgentConfigProperties agentConfig;

    public ToolResult run(Path workspaceDir, String... command) {
        return run(workspaceDir, command, Map.of());
    }

    /**
     * As {@link #run(Path, String...)}, plus variables the tool needs beyond the scrub allow-list
     * (Corepack's non-interactive download switch). They are applied after the scrub, so they
     * cannot reintroduce an application secret.
     */
    public ToolResult run(Path workspaceDir, String[] command, Map<String, String> extraEnvironment) {
        try {
            ProcessBuilder pb = new ProcessBuilder(command);
            pb.directory(workspaceDir.toFile());
            pb.redirectErrorStream(true);
            // Untrusted repository code (package-manager scripts, test fixtures) must
            // never see application secrets such as database or AI provider keys.
            ProcessSupport.scrubEnvironment(pb);
            if (!extraEnvironment.isEmpty()) {
                pb.environment().putAll(extraEnvironment);
            }

            int timeoutSeconds = timeoutSeconds();
            // The byte cap is the hard memory bound while draining the pipe; the
            // character cap is the presentation limit. The +1_000 headroom
            // makes the char cap the effective limit for ASCII-dominant output,
            // while multi-byte-heavy output may hit the byte cap first.
            ProcessSupport.CommandResult result = ProcessSupport.run(pb, timeoutSeconds,
                    TimeUnit.SECONDS, ToolOutput.MAX_TOOL_OUTPUT_CHARS + 1_000);

            if (!result.finished()) {
                return new ToolResult(false, -1, "",
                        "Tool execution timed out after " + timeoutSeconds + " seconds");
            }

            int exitCode = result.exitCode();
            boolean success = exitCode == 0;

            log.info("Tool {} with exit code {}",
                    success ? "succeeded" : "failed", exitCode);

            return ToolOutput.result(success, exitCode, result.output(), result.outputTruncated());

        } catch (IOException e) {
            log.error("Failed to execute tool: {}", e.getMessage());
            return new ToolResult(false, -1, "",
                    "Failed to execute tool: " + e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new ToolResult(false, -1, "",
                    "Tool execution interrupted");
        }
    }

    /** The configured per-command timeout. */
    public int timeoutSeconds() {
        return agentConfig.getValidation().getToolTimeoutSeconds();
    }
}
