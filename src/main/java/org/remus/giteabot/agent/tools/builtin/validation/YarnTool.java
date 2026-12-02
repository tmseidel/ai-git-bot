package org.remus.giteabot.agent.tools.builtin.validation;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.remus.giteabot.agent.packagemanager.PackageManagerDetection;
import org.remus.giteabot.agent.packagemanager.PackageManagerDetector;
import org.remus.giteabot.agent.packagemanager.YarnCommandBuilder;
import org.remus.giteabot.agent.tools.builtin.ToolCommandRunner;
import org.remus.giteabot.agent.tools.builtin.WorkspaceTool;
import org.remus.giteabot.agent.validation.Workspace;
import org.remus.giteabot.agent.validation.model.ToolResult;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

/**
 * Runs Yarn with the version the checkout pins. The command comes from
 * {@link YarnCommandBuilder}, which uses Corepack when present and may install Yarn
 * Classic through npm (only when the operator allowed it). Lockfile changes land in the
 * workspace like any other file, so the commit ({@code git add -A}) and the pull request
 * carry {@code package.json} and {@code yarn.lock} together.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class YarnTool implements WorkspaceTool {

    private final PackageManagerDetector packageManagerDetector;
    private final YarnCommandBuilder yarnCommandBuilder;
    private final ToolCommandRunner commandRunner;

    @Override
    public Set<String> names() {
        return Set.of("yarn");
    }

    @Override
    public ToolResult execute(Workspace workspace, List<String> arguments) throws IOException {
        if (arguments == null || arguments.isEmpty()) {
            return new ToolResult(false, -1, "",
                    "yarn requires at least one argument, for example install, add <package>, "
                            + "add -D <package>, remove <package>, run build, test or audit.");
        }

        Path workspaceDir = workspace.path();
        PackageManagerDetection detection = packageManagerDetector.detect(workspaceDir);
        YarnCommandBuilder.Invocation invocation = yarnCommandBuilder.build(detection, arguments);
        if (invocation.failed()) {
            log.info("Cannot run yarn in this workspace: {}", invocation.failure());
            return new ToolResult(false, -1, "", invocation.failure());
        }

        for (List<String> preparation : invocation.preparation()) {
            String preparedCommand = String.join(" ", preparation);
            log.info("Preparing the Yarn toolchain: {}", preparedCommand);
            ToolResult prepared = commandRunner.run(workspaceDir,
                    preparation.toArray(String[]::new), invocation.environment());
            if (!prepared.success()) {
                String detail = prepared.error().isBlank()
                        ? prepared.output() : prepared.error() + "\n" + prepared.output();
                return new ToolResult(false, prepared.exitCode(), "",
                        "Preparing the Yarn toolchain failed (" + preparedCommand + "): "
                                + detail.strip());
            }
        }

        log.info("Executing yarn ({}): {}", detection.evidence(), String.join(" ", arguments));
        return commandRunner.run(workspaceDir, invocation.command().toArray(String[]::new),
                invocation.environment());
    }
}
