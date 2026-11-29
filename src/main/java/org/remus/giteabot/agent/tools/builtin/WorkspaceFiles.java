package org.remus.giteabot.agent.tools.builtin;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * The filter the walking tools (search, find, tree) apply to every path they list. Resolving a
 * caller-supplied path is {@link org.remus.giteabot.agent.validation.Workspace#resolve}.
 */
public final class WorkspaceFiles {

    private WorkspaceFiles() {
    }

    /** Symlinks can point outside the workspace even when recursive walks do not follow directories. */
    public static boolean isVisible(Path path) {
        return !isGitInternal(path) && !Files.isSymbolicLink(path);
    }

    /** True when any path segment belongs to the repository's internal Git metadata. */
    private static boolean isGitInternal(Path path) {
        for (Path segment : path) {
            if (".git".equalsIgnoreCase(segment.toString())) {
                return true;
            }
        }
        return false;
    }
}
