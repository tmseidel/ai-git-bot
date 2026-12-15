package org.remus.giteabot.config;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

class BotLanguagesTest {

    @Test
    void normalize_acceptsSupportedCodesOnly() {
        assertThat(BotLanguages.normalize("pl")).isEqualTo("pl");
        assertThat(BotLanguages.normalize(" zh_CN ")).isEqualTo("zh_CN");
        assertThat(BotLanguages.normalize("")).isNull();
        assertThat(BotLanguages.normalize(null)).isNull();
        assertThat(BotLanguages.normalize("it")).isNull();
        assertThat(BotLanguages.normalize("PL")).isNull();
    }

    @Test
    void notSet_addsNoInstructionAndKeepsEnglish() {
        assertThat(BotLanguages.promptInstruction(null)).isNull();
        assertThat(BotLanguages.promptInstruction("")).isNull();
        assertThat(BotLanguages.promptInstruction("it")).isNull();
        assertThat(BotLanguages.locale(null)).isEqualTo(Locale.ENGLISH);
        assertThat(BotLanguages.text(null, "review.comment.title")).isEqualTo("AI Review");
        assertThat(BotLanguages.text("it", "review.comment.title")).isEqualTo("AI Review");
    }

    @Test
    void setLanguage_namesItInTheInstruction() {
        assertThat(BotLanguages.promptInstruction("pl"))
                .startsWith("Response language:")
                .contains("in Polish (Polski).")
                .contains("BLOCKER, MEDIUM and LOW unchanged");
        assertThat(BotLanguages.promptInstruction("zh_CN")).contains("in Chinese (简体中文).");
        assertThat(BotLanguages.promptInstruction("en")).contains("in English.");
    }

    @Test
    void setLanguage_readsTheFixedTextsFromItsBundle() {
        assertThat(BotLanguages.locale("zh_CN")).isEqualTo(Locale.SIMPLIFIED_CHINESE);
        assertThat(BotLanguages.text("pl", "review.comment.title")).isNotEqualTo("AI Review");
        assertThat(BotLanguages.text("de", "review.progress.tracking", "1234"))
                .contains("1234").doesNotContain("{0}");
        assertThat(BotLanguages.text(null, "review.progress.tracking", "1234"))
                .isEqualTo("Tracking the review progress for **PR #1234**.");
    }

    /** English lives in the base file: a German server must not answer "en" from messages_de. */
    @Test
    void english_doesNotFallBackToTheServerLocale() {
        Locale systemLocale = Locale.getDefault();
        try {
            Locale.setDefault(Locale.GERMANY);
            assertThat(BotLanguages.text("en", "review.comment.findings")).isEqualTo("Findings");
        } finally {
            Locale.setDefault(systemLocale);
        }
    }

    /**
     * Posted texts are read with {@link java.text.MessageFormat} when they take arguments: there a
     * lone apostrophe swallows the rest of the text (French "l'auteur" would print as "lauteur …"
     * without the placeholder), so it must be doubled. Without arguments the text is taken
     * literally and a doubled apostrophe would be posted as is. Every language must also keep the
     * English placeholders, or an argument (a reference, a command) silently disappears.
     */
    @Test
    void postedTexts_keepTheirPlaceholdersAndQuoteApostrophesInEveryLanguage() throws IOException {
        Properties english = bundle("messages.properties");
        List<String> problems = new ArrayList<>();
        for (I18nConfig.LocaleOption option : I18nConfig.SUPPORTED) {
            if (option.code().equals("en")) {
                continue;
            }
            Properties translated = bundle("messages_" + option.code() + ".properties");
            for (String key : english.stringPropertyNames()) {
                if (!key.matches("(review|feedback|lesson|prWorkflow|notice)\\..*")
                        || !translated.containsKey(key)) {
                    continue;
                }
                String value = translated.getProperty(key);
                if (!placeholders(value).equals(placeholders(english.getProperty(key)))) {
                    problems.add(option.code() + " " + key + ": placeholders differ");
                }
                boolean formatted = !placeholders(english.getProperty(key)).isEmpty();
                String unquoted = value.replace("''", "");
                if (formatted && unquoted.contains("'")) {
                    problems.add(option.code() + " " + key + ": lone apostrophe in a formatted text");
                }
                if (!formatted && value.contains("''")) {
                    problems.add(option.code() + " " + key + ": doubled apostrophe in a literal text");
                }
            }
        }
        assertThat(problems).isEmpty();
    }

    private static TreeSet<String> placeholders(String value) {
        TreeSet<String> found = new TreeSet<>();
        Matcher matcher = Pattern.compile("\\{\\d+}").matcher(value);
        while (matcher.find()) {
            found.add(matcher.group());
        }
        return found;
    }

    private static Properties bundle(String name) throws IOException {
        Properties properties = new Properties();
        try (InputStream in = BotLanguagesTest.class.getClassLoader().getResourceAsStream(name)) {
            assertThat(in).as(name).isNotNull();
            properties.load(new InputStreamReader(in, StandardCharsets.UTF_8));
        }
        return properties;
    }
}
