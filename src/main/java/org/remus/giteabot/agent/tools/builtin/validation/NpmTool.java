package org.remus.giteabot.agent.tools.builtin.validation;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.remus.giteabot.agent.packagemanager.PackageManagerDetection;
import org.remus.giteabot.agent.packagemanager.PackageManagerDetector;
import org.remus.giteabot.agent.tools.builtin.WorkspaceTool;
import org.remus.giteabot.agent.validation.Workspace;
import org.remus.giteabot.agent.validation.model.ToolResult;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.List;
import java.util.Set;

/**
 * npm for an npm-managed project, refused for a Yarn-managed one. The refusal is the
 * tool-layer enforcement: an npm install in a Yarn checkout ignores {@code yarn.lock}
 * and writes a {@code package-lock.json}, which the generated pull request would then
 * carry. The model's prompt says the same thing, but the prompt is not a guarantee.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class NpmTool implements WorkspaceTool {

    private final PackageManagerDetector packageManagerDetector;
    private final PathBinaryTool pathBinaryTool;

    @Override
    public Set<String> names() {
        return Set.of("npm");
    }

    @Override
    public ToolResult execute(Workspace workspace, List<String> arguments) throws IOException {
        PackageManagerDetection detection = packageManagerDetector.detect(workspace.path());
        if (detection.isYarn()) {
            log.info("Refusing npm: the workspace is Yarn-managed ({})", detection.evidence());
            return new ToolResult(false, -1, "",
                    "This repository is managed by Yarn (" + detection.evidence() + "), so npm is "
                            + "refused here — it would ignore yarn.lock and create a package-lock.json. "
                            + "Use the `yarn` tool for installs, dependency changes and scripts. If "
                            + "`yarn` is not in your tool list, ask the operator to enable it in the "
                            + "bot's tool configuration.");
        }
        return pathBinaryTool.execute(workspace, "npm", arguments);
    }
}
