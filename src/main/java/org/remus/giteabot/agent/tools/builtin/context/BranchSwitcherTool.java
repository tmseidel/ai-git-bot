package org.remus.giteabot.agent.tools.builtin.context;

import lombok.RequiredArgsConstructor;
import org.remus.giteabot.agent.tools.builtin.ToolCommandRunner;
import org.remus.giteabot.agent.tools.builtin.WorkspaceTool;
import org.remus.giteabot.agent.validation.Workspace;
import org.remus.giteabot.agent.validation.model.CommandResult;
import org.remus.giteabot.agent.validation.model.ToolResult;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * {@code branch-switcher <branch>}: fetches a branch from origin and checks it out in the workspace,
 * then verifies that HEAD is on it.
 */
@Component
@RequiredArgsConstructor
public class BranchSwitcherTool implements WorkspaceTool {

    private static final Pattern SIMPLE_BRANCH_NAME_PATTERN = Pattern.compile("[A-Za-z0-9._\\-/]+");

    private final ToolCommandRunner commandRunner;

    @Override
    public Set<String> names() {
        return Set.of("branch-switcher");
    }

    @Override
    public ToolResult execute(Workspace workspace, List<String> arguments) throws IOException {
        Path workspaceDir = workspace.path();
        if (arguments == null || arguments.isEmpty()) {
            return new ToolResult(false, -1, "", "branch-switcher requires a branch name argument");
        }

        String firstArg = arguments.getFirst();
        String requested = firstArg != null ? firstArg.strip() : "";
        String branch = normalizeBranchName(requested);
        if (branch == null || branch.isBlank()) {
            return new ToolResult(false, -1, "", "branch-switcher requires a non-empty branch name");
        }
        if (!SIMPLE_BRANCH_NAME_PATTERN.matcher(branch).matches()) {
            return new ToolResult(false, -1, "", "Invalid branch name");
        }

        ToolResult refCheck = commandRunner.run(workspaceDir,
                "git", "check-ref-format", "--branch", branch);
        if (!refCheck.success()) {
            return new ToolResult(false, refCheck.exitCode(), "",
                    "Invalid branch name for git: " + branch);
        }

        CommandResult fetch = workspace.fetchBranch(branch);
        if (!fetch.success()) {
            return new ToolResult(false, -1, "",
                    "Failed to fetch branch '" + branch + "' from origin: "
                            + normalizeToolMessage(fetch.output()));
        }

        ToolResult checkout = commandRunner.run(workspaceDir,
                "git", "checkout", "-B", branch, "refs/remotes/origin/" + branch);
        if (!checkout.success()) {
            return new ToolResult(false, checkout.exitCode(), "",
                    "Failed to switch to branch '" + branch + "': "
                            + normalizeToolMessage(checkout.output()));
        }

        ToolResult currentBranch = commandRunner.run(workspaceDir,
                "git", "rev-parse", "--abbrev-ref", "HEAD");
        if (!currentBranch.success()) {
            return new ToolResult(false, currentBranch.exitCode(), "",
                    "Failed to verify checked-out branch: " + normalizeToolMessage(currentBranch.output()));
        }
        String checkedOutBranch = normalizeToolMessage(currentBranch.output());
        if (!branch.equals(checkedOutBranch)) {
            return new ToolResult(false, -1, "",
                    "Branch switch verification failed");
        }

        return new ToolResult(true, 0, "Switched workspace branch to: " + checkedOutBranch, "");
    }

    private static String normalizeBranchName(String branchName) {
        if (branchName == null || branchName.isBlank()) {
            return null;
        }
        if (branchName.startsWith("refs/heads/")) {
            return branchName.substring("refs/heads/".length());
        }
        return branchName;
    }

    private static String normalizeToolMessage(String message) {
        if (message == null || message.isBlank()) {
            return "";
        }
        return message.replace('\n', ' ').replace('\r', ' ').strip();
    }
}
