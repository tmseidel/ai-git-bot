package org.remus.giteabot.learning.feedback;

import org.junit.jupiter.api.Test;
import org.remus.giteabot.config.BotLanguages;
import org.remus.giteabot.learning.feedback.model.FeedbackVerdict;

import static org.assertj.core.api.Assertions.assertThat;

class FeedbackHintTest {

    @Test
    void withoutALanguage_keepsTheEnglishHint() {
        assertThat(FeedbackHint.forReview("@ai_bot", "O12", null)).isEqualTo("---\n"
                + "Feedback on this review is welcome: answer with `@ai_bot feedback <target> <verdict> <why>`, "
                + "for example `@ai_bot feedback O12-F1 incorrect The check already exists in the filter`. "
                + "Verdicts: " + FeedbackVerdict.tokens() + ". Targets: `O12` for the whole review, "
                + "`O12`-style for one finding, or `O12-A` for the assessment. Feedback only records your "
                + "assessment; it never re-runs the review.");
        assertThat(FeedbackHint.forReview("@ai_bot", "O12"))
                .isEqualTo(FeedbackHint.forReview("@ai_bot", "O12", null));
    }

    @Test
    void withALanguage_translatesTheTextButKeepsTheCommandsAsTheParserAcceptsThem() {
        String hint = FeedbackHint.forReview("@ai_bot", "O12", "pl");

        assertThat(hint)
                .startsWith("---\n")
                .isNotEqualTo(FeedbackHint.forReview("@ai_bot", "O12", null))
                .contains("`@ai_bot feedback <target> <verdict> <why>`")
                .contains("`@ai_bot feedback O12-F1 incorrect The check already exists in the filter`")
                .contains(FeedbackVerdict.tokens())
                .contains("`O12-A`")
                .doesNotContain("{");
        assertThat(hint.substring(4)).isEqualTo(BotLanguages.text("pl", "review.feedbackHint",
                "@ai_bot", "O12-F1", FeedbackVerdict.tokens(), "O12"));
    }

    @Test
    void withoutAMention_thereIsNoHint() {
        assertThat(FeedbackHint.forReview(null, "O12", "pl")).isNull();
        assertThat(FeedbackHint.forReview("@ai_bot", null, "pl")).isNull();
    }
}
