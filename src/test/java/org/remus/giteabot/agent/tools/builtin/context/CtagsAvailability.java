package org.remus.giteabot.agent.tools.builtin.context;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

/** Whether the host has Universal Ctags with JSON output, which the end-to-end ctags tests need. */
final class CtagsAvailability {

    private CtagsAvailability() {
    }

    static boolean jsonCtagsAvailable() throws InterruptedException {
        try {
            Process process = new ProcessBuilder("ctags", "--list-features").redirectErrorStream(true).start();
            boolean finished = process.waitFor(5, TimeUnit.SECONDS);
            if (!finished) {
                process.destroyForcibly();
                return false;
            }
            return process.exitValue() == 0
                    && new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8).contains("json");
        } catch (IOException e) {
            return false;
        }
    }
}
