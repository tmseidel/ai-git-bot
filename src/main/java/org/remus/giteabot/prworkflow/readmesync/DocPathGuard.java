package org.remus.giteabot.prworkflow.readmesync;

import org.remus.giteabot.util.GlobSet;

import java.util.Locale;

/**
 * Single source of truth for deciding whether a workspace-relative path is an
 * allowed <em>documentation</em> target for the {@link ReadmeSyncWorkflow}.
 *
 * <p>Analogue of {@code UnitTestPathGuard}. A path is accepted only when it
 * BOTH:</p>
 * <ol>
 *   <li>is a Markdown file ({@code .md} / {@code .markdown}, case-insensitive) —
 *       the workflow only ever produces Markdown outputs, and</li>
 *   <li>matches at least one of the operator-configured include glob patterns
 *       (the same list defines the documentation input scope and the allowed
 *       output scope).</li>
 * </ol>
 *
 * <p>Both the write-time guard ({@code ReadmeSyncToolExecutor}) and the
 * pre-commit guard ({@code ReadmeSyncService}) delegate here so the two layers
 * can never drift apart.</p>
 *
 * <p>Patterns use the repository glob syntax of {@link org.remus.giteabot.util.Globs}; a {@code !} pattern
 * excludes again.</p>
 */
public final class DocPathGuard {

    private DocPathGuard() {
    }

    /**
     * @param includes the operator-configured include globs; empty means nothing is in scope
     * @param path     a workspace-relative path (forward or back slashes)
     * @return {@code true} when the path is Markdown AND matches an include pattern
     */
    public static boolean isAllowedDocPath(GlobSet includes, String path) {
        return path != null && isMarkdown(path) && includes.matches(path);
    }

    /** {@code true} when the path carries a Markdown filename extension. */
    public static boolean isMarkdown(String path) {
        if (path == null) {
            return false;
        }
        String lower = path.toLowerCase(Locale.ROOT);
        return lower.endsWith(".md") || lower.endsWith(".markdown");
    }
}
