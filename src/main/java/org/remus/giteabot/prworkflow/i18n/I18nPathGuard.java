package org.remus.giteabot.prworkflow.i18n;

import org.remus.giteabot.util.GlobSet;

import java.util.Locale;

/**
 * Single source of truth for deciding whether a workspace-relative path is an
 * in-scope i18n locale file for the {@link I18nCoverageWorkflow}, and for the
 * glob matching that drives it.
 *
 * <p>Analogue of {@code DocPathGuard}. A path is accepted only when it BOTH:</p>
 * <ol>
 *   <li>carries a supported i18n file extension ({@code .properties} for
 *       {@code messages_*.properties}-style files, {@code .json} for
 *       {@code i18n/*.json}-style files), and</li>
 *   <li>matches at least one of the operator-configured include glob patterns
 *       (the same list defines the detection input scope and the allowed write
 *       scope).</li>
 * </ol>
 *
 * <p>Both the write-time guard ({@code I18nToolExecutor}) and the pre-commit
 * guard ({@code I18nCoverageService}) delegate here so the two layers can never
 * drift apart.</p>
 *
 * <p>Patterns use the repository glob syntax of {@link org.remus.giteabot.util.Globs}; a {@code !} pattern
 * excludes again.</p>
 */
public final class I18nPathGuard {

    private I18nPathGuard() {
    }

    /**
     * @param includes the operator-configured include globs; empty means nothing is in scope
     * @param path     a workspace-relative path (forward or back slashes)
     * @return {@code true} when the path is a supported i18n file AND matches an
     *         include pattern
     */
    public static boolean isAllowedI18nPath(GlobSet includes, String path) {
        return path != null && isSupportedI18nFile(path) && includes.matches(path);
    }

    /** {@code true} when the path carries a supported i18n filename extension. */
    public static boolean isSupportedI18nFile(String path) {
        return isProperties(path) || isJson(path);
    }

    /** {@code true} when the path is a {@code .properties} resource bundle. */
    public static boolean isProperties(String path) {
        return path != null && path.toLowerCase(Locale.ROOT).endsWith(".properties");
    }

    /** {@code true} when the path is a {@code .json} translation file. */
    public static boolean isJson(String path) {
        return path != null && path.toLowerCase(Locale.ROOT).endsWith(".json");
    }
}
