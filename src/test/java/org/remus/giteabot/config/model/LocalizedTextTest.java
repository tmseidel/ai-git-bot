package org.remus.giteabot.config.model;

import org.junit.jupiter.api.Test;
import org.remus.giteabot.config.BotLanguages;

import static org.assertj.core.api.Assertions.assertThat;

class LocalizedTextTest {

    @Test
    void english_isTheBaseBundleText() {
        LocalizedText text = LocalizedText.of("lesson.rejected.unknownLesson", "L17");

        assertThat(text.english()).isEqualTo("No lesson L17 is available here.");
        assertThat(text.in(null)).isEqualTo(text.english());
    }

    @Test
    void in_aSetLanguage_readsThatBundleAndKeepsTheArguments() {
        LocalizedText text = LocalizedText.of("lesson.rejected.unknownLesson", "L17");

        assertThat(text.in("pl"))
                .isEqualTo(BotLanguages.text("pl", "lesson.rejected.unknownLesson", "L17"))
                .contains("L17")
                .isNotEqualTo(text.english());
    }

    /** A count goes in as text: MessageFormat would print 2000 as "2,000" (or "2.000" in German). */
    @Test
    void numbers_areNotReformattedPerLocale() {
        LocalizedText text = LocalizedText.of("lesson.rejected.textTooLong", 2000, 2345);

        assertThat(text.args()).containsExactly("2000", "2345");
        assertThat(text.english()).isEqualTo("A lesson is at most 2000 characters; this one has 2345.");
        assertThat(text.in("de")).contains("2000").contains("2345");
    }
}
