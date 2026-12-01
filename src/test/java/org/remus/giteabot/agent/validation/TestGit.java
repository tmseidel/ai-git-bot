package org.remus.giteabot.agent.validation;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Runs the real {@code git} binary for tests that build a repository fixture on disk. A failing
 * command fails the test with git's own output, so a broken fixture is not mistaken for a bug in the
 * code under test.
 */
public final class TestGit {

    private TestGit() {
    }

    /**
     * Runs {@code git args...} in {@code directory} and asserts that it exits with 0.
     *
     * @return stdout and stderr combined, as git printed them
     */
    public static String run(Path directory, String... args) throws IOException {
        List<String> command = new ArrayList<>(List.of("git"));
        command.addAll(List.of(args));
        Process process = new ProcessBuilder(command)
                .directory(directory.toFile())
                .redirectErrorStream(true)
                .start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        try {
            assertThat(process.waitFor())
                    .as("git %s failed: %s", String.join(" ", args), output)
                    .isZero();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException(e);
        }
        return output;
    }

    /** {@link #run} for a command whose single-line answer the test reads, without the line break. */
    public static String output(Path directory, String... args) throws IOException {
        return run(directory, args).trim();
    }
}
