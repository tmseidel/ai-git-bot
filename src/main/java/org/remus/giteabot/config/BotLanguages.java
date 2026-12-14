package org.remus.giteabot.config;

import org.springframework.context.support.ResourceBundleMessageSource;

import java.util.Locale;

/**
 * The optional per-bot response language (#680): the language a bot writes the texts it posts in.
 *
 * <p>A language is one of the supported UI languages ({@link I18nConfig#SUPPORTED}), stored by its
 * code ({@code pl}, {@code zh_CN}, ...). {@code null} means "not set": the bot behaves as before,
 * nothing is added to its system prompt and its fixed texts are English. An unknown code (for
 * example from an imported configuration) is treated as not set.</p>
 *
 * <p>Fixed texts come from the {@code messages} bundles the web UI uses, read through a
 * stand-alone message source with the same settings as Spring's ({@code spring.messages.*}), so
 * the classes that render posted comments need no Spring wiring.</p>
 */
public final class BotLanguages {

    private static final ResourceBundleMessageSource MESSAGES = messageSource();

    private BotLanguages() {
    }

    /** The supported code for {@code code}, or {@code null} when it is blank or not supported. */
    public static String normalize(String code) {
        if (code == null || code.isBlank()) {
            return null;
        }
        String trimmed = code.strip();
        return I18nConfig.SUPPORTED.stream()
                .map(I18nConfig.LocaleOption::code)
                .filter(trimmed::equals)
                .findFirst()
                .orElse(null);
    }

    public static boolean isSupported(String code) {
        return normalize(code) != null;
    }

    /** The locale of a set language; English when the language is not set. */
    public static Locale locale(String code) {
        String normalized = normalize(code);
        if (normalized == null) {
            return Locale.ENGLISH;
        }
        return Locale.forLanguageTag(normalized.replace('_', '-'));
    }

    /**
     * The instruction appended to every system prompt of a bot with a set language, or
     * {@code null} when the language is not set: then nothing is appended.
     */
    public static String promptInstruction(String code) {
        String normalized = normalize(code);
        if (normalized == null) {
            return null;
        }
        String language = languageName(normalized);
        return "Response language: write every text meant for people (review comments and their "
                + "fields, summaries, explanations, answers, the notes you write before or between tool "
                + "calls, issue and pull request descriptions) in "
                + language + ". Keep code, identifiers, file paths, commands and fixed tokens such as "
                + "BLOCKER, MEDIUM and LOW unchanged; code comments and commit messages follow the "
                + "repository's existing conventions.";
    }

    /**
     * A fixed text in the bot's language, English when the language is not set. Messages with
     * arguments use {@link java.text.MessageFormat} syntax, messages without are taken literally.
     */
    public static String text(String code, String key, Object... args) {
        return MESSAGES.getMessage(key, args == null || args.length == 0 ? null : args, locale(code));
    }

    /** English name plus native name, e.g. {@code Polish (Polski)}. */
    private static String languageName(String code) {
        Locale locale = Locale.forLanguageTag(code.replace('_', '-'));
        String nativeName = I18nConfig.SUPPORTED.stream()
                .filter(option -> option.code().equals(code))
                .map(I18nConfig.LocaleOption::displayName)
                .findFirst()
                .orElse(code);
        String englishName = locale.getDisplayLanguage(Locale.ENGLISH);
        return englishName.equalsIgnoreCase(nativeName) ? englishName : englishName + " (" + nativeName + ")";
    }

    private static ResourceBundleMessageSource messageSource() {
        ResourceBundleMessageSource source = new ResourceBundleMessageSource();
        source.setBasename("messages");
        source.setDefaultEncoding("UTF-8");
        // Same as spring.messages.fallback-to-system-locale=false: English lives in the base file,
        // and "en" must not resolve to the bundle of the server's own locale.
        source.setFallbackToSystemLocale(false);
        return source;
    }
}
