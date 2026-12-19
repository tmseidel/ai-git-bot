package org.remus.giteabot.prworkflow.e2e.workspace;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * Configuration of the E2E test workspaces, prefix {@code ai-git-bot.e2e}.
 */
@Data
@AllArgsConstructor
@NoArgsConstructor
@Component
@ConfigurationProperties(prefix = "ai-git-bot.e2e")
public class E2eWorkspaceProperties {

    /**
     * Absolute root for the generated per-run workspaces. Empty means
     * {@code ${java.io.tmpdir}/ai-bot-pr-tests}.
     */
    private String workspaceRoot;

    /** Whether {@code npm install} runs in a freshly scaffolded workspace. */
    private boolean npmInstallEnabled = true;
}
