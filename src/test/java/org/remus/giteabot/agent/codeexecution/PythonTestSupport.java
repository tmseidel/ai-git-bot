package org.remus.giteabot.agent.codeexecution;

import org.junit.jupiter.api.Assumptions;
import org.remus.giteabot.agent.validation.model.ToolResult;

import java.io.IOException;
import java.util.concurrent.TimeUnit;

/**
 * What the code-execution tests share: whether a real {@code python3} is on the path, and stand-ins
 * for the tool surface a program calls into.
 */
public final class PythonTestSupport {

    /** Detected once per JVM: starting an interpreter costs more than the tests that need it. */
    private static Boolean python3Available;

    private PythonTestSupport() {
    }

    /** Whether {@code python3 --version} runs and succeeds on this host. */
    public static synchronized boolean python3Available() {
        if (python3Available == null) {
            python3Available = detectPython3();
        }
        return python3Available;
    }

    /** Skips the calling test where the host has no {@code python3}. */
    public static void assumePython3() {
        Assumptions.assumeTrue(python3Available(), "python3 is not installed");
    }

    private static boolean detectPython3() {
        try {
            Process process = new ProcessBuilder("python3", "--version")
                    .redirectErrorStream(true).start();
            return process.waitFor(10, TimeUnit.SECONDS) && process.exitValue() == 0;
        } catch (IOException e) {
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /** A successful tool result with the given output. */
    static ToolResult ok(String output) {
        return new ToolResult(true, 0, output, "");
    }

    /** An executor that answers every call with the same result. */
    static PythonToolExecutor returns(ToolResult result) {
        return (tool, arguments) -> result;
    }
}
