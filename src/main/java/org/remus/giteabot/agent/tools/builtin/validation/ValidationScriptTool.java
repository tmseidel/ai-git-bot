package org.remus.giteabot.agent.tools.builtin.validation;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.remus.giteabot.agent.tools.builtin.ToolCommandRunner;
import org.remus.giteabot.agent.tools.builtin.WorkspaceTool;
import org.remus.giteabot.agent.validation.Workspace;
import org.remus.giteabot.agent.tools.model.ToolResult;
import org.remus.giteabot.util.ProcessSupport;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * Runs the validation script committed inside the repository (the {@code execute}
 * tool), addressed by its repository-relative path. The path must resolve to an
 * executable regular file inside the workspace and is executed directly — never
 * through a shell — so the argument cannot smuggle additional commands. Arguments
 * after the path are forwarded verbatim; exit code {@code 0} means passed.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ValidationScriptTool implements WorkspaceTool {

    private final ToolCommandRunner commandRunner;

    @Override
    public Set<String> names() {
        return Set.of("execute");
    }

    @Override
    public ToolResult execute(Workspace workspace, List<String> arguments) throws IOException {
        if (arguments == null || arguments.isEmpty()
                || arguments.getFirst() == null || arguments.getFirst().isBlank()) {
            return new ToolResult(false, -1, "",
                    "execute requires the repository-relative path to a validation script "
                            + "(for example scripts/validate.sh).");
        }

        Path workspaceDir = workspace.path();
        String relativePath = arguments.getFirst().strip();
        Path script = workspace.resolve(relativePath);
        if (!Files.isRegularFile(script)) {
            return new ToolResult(false, -1, "",
                    "Validation script not found inside the repository: " + relativePath);
        }

        String status = scriptStatus(workspaceDir, relativePath);
        if (status == null) {
            return new ToolResult(false, -1, "",
                    "Validation script could not be verified against the repository: " + relativePath
                            + " (git status failed — is the workspace a git checkout?)");
        }
        if (!status.isEmpty()) {
            return new ToolResult(false, -1, "",
                    "Validation script must be the committed version: " + relativePath
                            + " differs from HEAD (" + status + "). Editing the script cannot"
                            + " change the validation result.");
        }
        // After the version check: a script the agent wrote is refused either way, and this message
        // would only send it off to change the file mode first.
        if (!Files.isExecutable(script)) {
            return new ToolResult(false, -1, "",
                    "Validation script is not executable: " + relativePath
                            + ". Commit the executable bit (chmod +x / git update-index --chmod=+x) — "
                            + "the tool never falls back to a shell interpreter.");
        }

        List<String> command = new ArrayList<>(arguments.size());
        command.add(script.toAbsolutePath().toString());
        command.addAll(arguments.subList(1, arguments.size()));

        log.info("Executing repository validation script: {}", relativePath);
        // Pre-flight checks and the launch are not atomic: the file could be swapped in
        // between, but only by something already inside the workspace — accepted.
        return commandRunner.run(workspaceDir, command.toArray(String[]::new));
    }

    /**
     * Porcelain status of the script: {@code ""} when it matches HEAD, non-empty when it is
     * modified, staged, untracked, deleted or ignored, {@code null} when git could not be
     * asked. {@code --ignored} matters because an ignored script never appears in a plain
     * status, yet it is just as editable by the agent.
     */
    private String scriptStatus(Path workspaceDir, String relativePath) {
        try {
            ProcessBuilder pb = new ProcessBuilder(
                    "git", "status", "--porcelain", "--ignored", "--", relativePath);
            pb.directory(workspaceDir.toFile());
            pb.redirectErrorStream(true);
            ProcessSupport.scrubEnvironment(pb);

            ProcessSupport.CommandResult result = ProcessSupport.run(pb,
                    commandRunner.timeoutSeconds(), TimeUnit.SECONDS, 1_000);
            return result.finished() && result.exitCode() == 0 ? result.output().strip() : null;
        } catch (IOException e) {
            log.warn("Could not read the git status of {}: {}", relativePath, e.getMessage());
            return null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        }
    }
}
