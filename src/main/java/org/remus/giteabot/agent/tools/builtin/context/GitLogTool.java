package org.remus.giteabot.agent.tools.builtin.context;

import lombok.RequiredArgsConstructor;
import org.remus.giteabot.agent.tools.builtin.ToolCommandRunner;
import org.remus.giteabot.agent.tools.builtin.ToolOutput;
import org.remus.giteabot.agent.tools.builtin.WorkspaceTool;
import org.remus.giteabot.agent.validation.Workspace;
import org.remus.giteabot.agent.validation.model.ToolResult;
import org.remus.giteabot.util.NumberSupport;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * {@code git-log}. Arguments are {@code [path] [limit]} in any order, plus an allow-list of filters:
 * {@code --author}, {@code --committer}, {@code --since}/{@code --after}, {@code --until}/{@code --before},
 * {@code --grep} (with {@code -i}, {@code --all-match}), {@code -S}/{@code -G} pickaxe, {@code --no-merges},
 * {@code --merges} and {@code --follow} (with a path). A count ({@code -20}, {@code -n 20},
 * {@code --max-count=20}) sets the limit, clamped to 1..{@value #MAX_GIT_LOG_LIMIT}. Every other option is
 * ignored and named in the result, so the model knows its filter had no effect.
 */
@Component
@RequiredArgsConstructor
public class GitLogTool implements WorkspaceTool {

    private static final int DEFAULT_GIT_LOG_LIMIT = 10;
    static final int MAX_GIT_LOG_LIMIT = 200;
    private static final Pattern GIT_LOG_COUNT_FLAG = Pattern.compile("-(\\d+)|(?:-n|--max-count=)(\\d+)");
    /** Filters passed to git, always as {@code --name=value} so a value can never become an option itself. */
    private static final Map<String, String> GIT_LOG_VALUE_FILTERS = Map.of(
            "--author", "--author", "--committer", "--committer", "--grep", "--grep",
            "--since", "--since", "--after", "--since", "--until", "--until", "--before", "--until");
    private static final Set<String> GIT_LOG_SWITCHES = Set.of(
            "-i", "--regexp-ignore-case", "--all-match", "--no-merges", "--merges");
    /** Unsupported options that take a value: the value is ignored with them instead of becoming the path. */
    private static final Set<String> GIT_LOG_IGNORED_VALUE_OPTIONS = Set.of(
            "--format", "--pretty", "--date", "--output", "--skip", "-L", "--decorate");

    private final ToolCommandRunner commandRunner;

    @Override
    public Set<String> names() {
        return Set.of("git-log");
    }

    @Override
    public ToolResult execute(Workspace workspace, List<String> arguments) throws IOException {
        Path workspaceDir = workspace.path();
        String relativePath = null;
        int limit = DEFAULT_GIT_LOG_LIMIT;
        List<String> filters = new ArrayList<>();
        List<String> ignored = new ArrayList<>();
        boolean follow = false;
        List<String> args = arguments == null ? List.of() : arguments;
        for (int i = 0; i < args.size(); i++) {
            String argument = args.get(i);
            if (argument == null || argument.isBlank()) {
                continue;
            }
            String name = argument.contains("=") ? argument.substring(0, argument.indexOf('=')) : argument;
            Matcher count = GIT_LOG_COUNT_FLAG.matcher(argument);
            if (count.matches()) {
                limit = clampGitLogLimit(count.group(1) != null ? count.group(1) : count.group(2));
            } else if (("-n".equals(argument) || "--max-count".equals(argument))
                    && i + 1 < args.size() && NumberSupport.isDigits(args.get(i + 1))) {
                limit = clampGitLogLimit(args.get(++i));
            } else if (GIT_LOG_VALUE_FILTERS.containsKey(name)) {
                String value = argument.contains("=") ? argument.substring(argument.indexOf('=') + 1)
                        : i + 1 < args.size() ? args.get(++i) : null;
                if (value != null && !value.isBlank()) {
                    filters.add(GIT_LOG_VALUE_FILTERS.get(name) + "=" + value);
                }
            } else if (argument.startsWith("-S") || argument.startsWith("-G")) {
                // pickaxe: "-S text" or "-Stext"; git takes the value glued to the flag
                String value = argument.length() > 2 ? argument.substring(2)
                        : i + 1 < args.size() ? args.get(++i) : null;
                if (value != null && !value.isEmpty()) {
                    filters.add(argument.substring(0, 2) + value);
                }
            } else if (GIT_LOG_SWITCHES.contains(argument)) {
                filters.add(argument);
            } else if ("--follow".equals(argument)) {
                follow = true;
            } else if (argument.startsWith("-")) {
                String skippedValue = GIT_LOG_IGNORED_VALUE_OPTIONS.contains(argument) && i + 1 < args.size()
                        ? " " + args.get(++i) : "";
                ignored.add(argument + skippedValue);
            } else if (NumberSupport.isDigits(argument)) {
                limit = clampGitLogLimit(argument);
            } else if (relativePath == null) {
                relativePath = argument;
            } else {
                ignored.add(argument);
            }
        }

        List<String> command = new ArrayList<>(List.of(
                "git", "log", "--date=short", "--pretty=format:%h %ad %an %s", "-n", String.valueOf(limit)));
        command.addAll(filters);
        if (relativePath != null) {
            workspace.resolve(relativePath); // rejects a path outside the workspace
            if (follow) {
                command.add("--follow");
            }
            command.add("--");
            command.add(relativePath);
        } else if (follow) {
            ignored.add("--follow (needs a path)");
        }
        ToolResult result = commandRunner.run(workspaceDir, command.toArray(String[]::new));
        if (!result.success()) {
            return result;
        }
        String output = result.output();
        if (output == null || output.isBlank()) {
            output = (relativePath == null ? "No commits found" : "No commits found for path: " + relativePath)
                    + (filters.isEmpty() ? "" : " (filters: " + String.join(" ", filters) + ")")
                    + (relativePath == null && filters.isEmpty() ? "." : "");
        }
        if (!ignored.isEmpty()) {
            output = output.stripTrailing() + "\nIgnored unsupported options: " + String.join(", ", ignored);
        }
        return ToolOutput.result(true, 0, output, result.outputTruncated());
    }

    /** A count from the model; anything outside 1..{@value #MAX_GIT_LOG_LIMIT}, also absurdly long digit runs, is clamped. */
    private static int clampGitLogLimit(String digits) {
        if (digits.length() > 4) {
            return MAX_GIT_LOG_LIMIT;
        }
        return Math.clamp(Integer.parseInt(digits), 1, MAX_GIT_LOG_LIMIT);
    }
}
