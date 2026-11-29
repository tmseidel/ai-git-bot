package org.remus.giteabot.agent.tools.builtin.context;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.remus.giteabot.agent.tools.builtin.ToolCommandRunner;
import org.remus.giteabot.agent.validation.ToolResult;
import org.remus.giteabot.agent.validation.Workspace;
import org.remus.giteabot.config.AgentConfigProperties;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** Focused tests of {@link GitLogTool}. */
class GitLogToolTest {

    private final GitLogTool tool = new GitLogTool(new ToolCommandRunner(new AgentConfigProperties()));

    @TempDir
    Path tempDir;

    @Test
    void ignoresFlagsAndReadsCounts() throws Exception {
        initRepoWithCommits("first", "second", "third");

        ToolResult flags = tool.execute(Workspace.unmanaged(tempDir), List.of("--oneline", "-2"));
        ToolResult maxCount = tool.execute(Workspace.unmanaged(tempDir), List.of("-n", "1"));
        ToolResult pathAndLimit = tool.execute(Workspace.unmanaged(tempDir), List.of("file.txt", "5"));

        assertThat(flags.success()).isTrue();
        assertThat(flags.output()).contains("third").contains("second").doesNotContain("first");
        assertThat(maxCount.output()).contains("third").doesNotContain("second");
        assertThat(pathAndLimit.output()).contains("first").contains("third");
    }

    @Test
    void reportsNoCommitsInsteadOfEmptyOutput() throws Exception {
        initRepoWithCommits("only");
        Files.writeString(tempDir.resolve("untracked.txt"), "x");

        ToolResult result = tool.execute(Workspace.unmanaged(tempDir), List.of("untracked.txt"));

        assertThat(result.success()).isTrue();
        assertThat(result.output()).isEqualTo("No commits found for path: untracked.txt");
    }

    @Test
    void passesAllowedFiltersAsOptionValues() throws Exception {
        git("init", "-q");
        commitAs("alice", "add feature", "alpha");
        commitAs("bob", "fix bug", "beta");

        ToolResult author = tool.execute(Workspace.unmanaged(tempDir), List.of("--author", "alice"));
        ToolResult grep = tool.execute(Workspace.unmanaged(tempDir), List.of("--grep=fix"));
        ToolResult pickaxe = tool.execute(Workspace.unmanaged(tempDir), List.of("-S", "beta"));
        ToolResult noMatch = tool.execute(Workspace.unmanaged(tempDir), List.of("--author", "nobody"));
        // a value is always passed as --name=value, so it cannot turn into an option of its own
        ToolResult injected = tool.execute(Workspace.unmanaged(tempDir), List.of("--author", "--output=evil.txt"));
        ToolResult unsupported = tool.execute(Workspace.unmanaged(tempDir), List.of("--stat", "--format", "%H"));

        assertThat(author.output()).contains("add feature").doesNotContain("fix bug");
        assertThat(grep.output()).contains("fix bug").doesNotContain("add feature");
        assertThat(pickaxe.output()).contains("fix bug").doesNotContain("add feature");
        assertThat(noMatch.output()).isEqualTo("No commits found (filters: --author=nobody)");
        assertThat(injected.output()).startsWith("No commits found (filters: --author=--output=evil.txt)");
        assertThat(tempDir.resolve("evil.txt")).doesNotExist();
        assertThat(unsupported.output()).contains("fix bug").contains("add feature")
                .endsWith("Ignored unsupported options: --stat, --format %H");
    }

    @Test
    void clampsCountsAndNeedsAPathForFollow() throws Exception {
        git("init", "-q");
        commitAs("alice", "add feature", "alpha");
        commitAs("bob", "fix bug", "beta");

        ToolResult huge = tool.execute(Workspace.unmanaged(tempDir), List.of("-99999999999"));
        ToolResult zero = tool.execute(Workspace.unmanaged(tempDir), List.of("0"));
        ToolResult follow = tool.execute(Workspace.unmanaged(tempDir), List.of("--follow"));

        assertThat(huge.success()).isTrue();
        assertThat(huge.output()).contains("add feature").contains("fix bug");
        assertThat(zero.output()).contains("fix bug").doesNotContain("add feature");
        assertThat(follow.output()).endsWith("Ignored unsupported options: --follow (needs a path)");
    }

    private void commitAs(String author, String message, String content) throws Exception {
        Files.writeString(tempDir.resolve("file.txt"), content);
        git("add", "file.txt");
        git("-c", "user.name=" + author, "-c", "user.email=" + author + "@example.com", "commit", "-q", "-m", message);
    }

    private void initRepoWithCommits(String... messages) throws Exception {
        git("init", "-q");
        for (String message : messages) {
            Files.writeString(tempDir.resolve("file.txt"), message);
            git("add", "file.txt");
            git("-c", "user.name=test", "-c", "user.email=test@example.com", "commit", "-q", "-m", message);
        }
    }

    private void git(String... args) throws Exception {
        List<String> command = new ArrayList<>(List.of("git"));
        command.addAll(List.of(args));
        Process process = new ProcessBuilder(command).directory(tempDir.toFile()).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes());
        assertThat(process.waitFor()).as(output).isZero();
    }
}
