package org.remus.giteabot.config.model;

import org.remus.giteabot.config.BotLanguages;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/**
 * A text the bot posts, kept as its {@code messages*.properties} key plus arguments until the
 * language it is posted in is known (#687). Rejections and help messages are created deep in
 * services and parsers that do not know the bot; the handler that posts them resolves them in the
 * bot's response language.
 *
 * <p>Arguments are stored as strings, so numbers are not reformatted per locale (a limit of 2000
 * stays {@code 2000}, never {@code 2,000}).</p>
 *
 * @param key  message key; a message with arguments uses {@link java.text.MessageFormat} syntax
 * @param args the arguments in placeholder order
 */
public record LocalizedText(String key, List<String> args) {

    public LocalizedText {
        Objects.requireNonNull(key, "key");
        args = args == null ? List.of() : List.copyOf(args);
    }

    public static LocalizedText of(String key, Object... args) {
        return new LocalizedText(key, args == null ? List.of()
                : Arrays.stream(args).map(String::valueOf).toList());
    }

    /** The text in {@code language} (a bot's response language), English when it is not set. */
    public String in(String language) {
        return BotLanguages.text(language, key, args.toArray());
    }

    /** The English text, as written to logs and exception messages. */
    public String english() {
        return in(null);
    }
}
