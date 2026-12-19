package org.remus.giteabot.agent.validation;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * Agent workspace configuration, prefix {@code giteabot.workspaces}. All properties are
 * env-overridable ({@code GITEABOT_WORKSPACES_DIR}, {@code GITEABOT_WORKSPACES_CLONE_TIMEOUT_SECONDS}).
 */
@Data
@AllArgsConstructor
@NoArgsConstructor
@Component
@ConfigurationProperties(prefix = "giteabot.workspaces")
public class WorkspaceProperties {

    /**
     * Optional host-visible root for private agent workspace parents. Empty means the
     * workspaces are created in {@code java.io.tmpdir}.
     */
    private String dir;

    /** Budget for a single clone, fetch or checkout while preparing an agent workspace. */
    private int cloneTimeoutSeconds = 300;
}
