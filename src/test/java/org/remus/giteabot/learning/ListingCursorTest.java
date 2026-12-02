package org.remus.giteabot.learning;

import org.junit.jupiter.api.Test;
import org.remus.giteabot.learning.feedback.model.FeedbackScope;

import static org.assertj.core.api.Assertions.assertThat;

class ListingCursorTest {

    private static final FeedbackScope SCOPE = new FeedbackScope(1L, 2L, " Acme ", "Web", 9L);

    @Test
    void tokensKeepTheirWireFormat() {
        // Pinned from the per-listing cursors this class replaced (FeedbackCursor without a kind,
        // LessonCursor with "lessons"): a client paging across the upgrade must still be able to
        // continue.
        assertThat(ListingCursor.encode(123L, null, SCOPE, "pr:9")).isEqualTo("MTIzLjhkYWZkNzZkOWQ5NWQ0NjA");
        assertThat(ListingCursor.encode(5L, null, SCOPE, "repository")).isEqualTo("NS5hMjk3NDE4M2E4ODAyNzVl");
        assertThat(ListingCursor.encode(77L, "lessons", SCOPE, "all")).isEqualTo("NzcuMTg5ZGM1YjA0NDQxYTkxNQ");
        assertThat(ListingCursor.encode(1L, "lessons", new FeedbackScope(1L, 2L, null, null, null), "all"))
                .isEqualTo("MS4yYjIxZjIzYWUxODNhMzIw");
    }

    @Test
    void aCursorOnlyDecodesInsideItsOwnListing() {
        String token = ListingCursor.encode(42L, "lessons", SCOPE, "all");

        assertThat(ListingCursor.decode(token, "lessons", SCOPE, "all")).hasValue(42L);
        assertThat(ListingCursor.decode(token, null, SCOPE, "all")).isEmpty();
        assertThat(ListingCursor.decode(token, "lessons", SCOPE, "ACTIVE")).isEmpty();
        assertThat(ListingCursor.decode(token, "lessons", new FeedbackScope(1L, 3L, "acme", "web", 9L), "all"))
                .isEmpty();
    }

    @Test
    void malformedTokensAndNonPositiveIdsAreRefused() {
        assertThat(ListingCursor.decode("%%%", null, SCOPE, "pr:9")).isEmpty();
        assertThat(ListingCursor.decode("42", null, SCOPE, "pr:9")).isEmpty();
        assertThat(ListingCursor.decode(ListingCursor.encode(0L, null, SCOPE, "pr:9"), null, SCOPE, "pr:9"))
                .isEmpty();
    }
}
