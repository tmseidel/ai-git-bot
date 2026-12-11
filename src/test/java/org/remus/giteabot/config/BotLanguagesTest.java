package org.remus.giteabot.config;

import org.junit.jupiter.api.Test;

import java.util.Locale;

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
}
