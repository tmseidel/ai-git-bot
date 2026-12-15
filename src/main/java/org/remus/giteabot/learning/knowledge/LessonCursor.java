package org.remus.giteabot.learning.knowledge;

import org.remus.giteabot.config.model.LocalizedText;
import org.remus.giteabot.learning.ListingCursor;
import org.remus.giteabot.learning.feedback.model.FeedbackScope;
import org.remus.giteabot.learning.knowledge.model.LessonState;

/**
 * Opaque continuation token for {@code learning list}: a {@link ListingCursor} bound to the state
 * filter. A cursor copied into another repository or bot, or from {@code list active} into
 * {@code list}, is refused.
 */
public final class LessonCursor {

    /**
     * Part of the fingerprint since lesson cursors existed ({@code v1|lessons|…}); changing or
     * dropping it invalidates every lesson cursor already handed out.
     */
    private static final String KIND = "lessons";

    private LessonCursor() {
    }

    public static String encode(FeedbackScope scope, LessonState filter, long lastId) {
        return ListingCursor.encode(lastId, KIND, scope, listing(filter));
    }

    /** @return the id to continue below; throws when the token is not a cursor of this listing */
    public static long decode(String token, FeedbackScope scope, LessonState filter) {
        return ListingCursor.decode(token, KIND, scope, listing(filter))
                .orElseThrow(() -> new LessonRejectedException("invalid-cursor",
                        LocalizedText.of("lesson.rejected.invalidCursor")));
    }

    private static String listing(LessonState filter) {
        return filter == null ? "all" : filter.name();
    }
}
