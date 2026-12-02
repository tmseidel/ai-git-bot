package org.remus.giteabot.reviewquality;

import org.junit.jupiter.api.Test;
import org.remus.giteabot.reviewquality.model.ReviewQualityViews;

import static org.assertj.core.api.Assertions.assertThat;

/** The Authors tab: sorting by name and grouping authors below the minimum number of pull requests. */
class AuthorsTabTest {

    private final ReviewQualityFixture facts = new ReviewQualityFixture();

    @Test
    void authorsAreSortedByNameAndSmallSamplesGroupedAsOthers() {
        for (int pr = 1; pr <= 2; pr++) {
            facts.review("web", pr, "2026-11-0" + pr + "T10:00:00Z", true, "zoe");
            facts.review("web", 10 + pr, "2026-11-0" + pr + "T11:00:00Z", true, "Alex");
        }
        facts.review("web", 30, "2026-11-05T10:00:00Z", true, "kim");
        facts.review("web", 31, "2026-11-05T11:00:00Z", true, null);

        ReviewQualityViews.AuthorsView view = new AuthorsTab(facts.figures()).view(true, 2, 0, 20);
        assertThat(view.rows().rows()).extracting(ReviewQualityViews.AuthorRow::author)
                .containsExactly("Alex", "zoe", null);
        assertThat(view.rows().rows().getLast().others()).isTrue();
        assertThat(view.rows().rows().getLast().othersCount()).isEqualTo(1);
        assertThat(new AuthorsTab(facts.figures()).view(false, 2, 0, 20).rows().rows()).isEmpty();
    }
}
