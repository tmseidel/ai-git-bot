package org.remus.giteabot.learning.feedback;

import org.remus.giteabot.config.model.LocalizedText;
import org.remus.giteabot.learning.ListingCursor;
import org.remus.giteabot.learning.feedback.model.FeedbackScope;

/**
 * Opaque continuation token for {@code feedback list}: a {@link ListingCursor} bound to the
 * pull request, or to the whole repository for a repository-wide listing. A cursor copied into
 * another pull request, repository or bot — or from a pull-request listing into a repository
 * listing — is refused.
 */
public final class FeedbackCursor {

    private FeedbackCursor() {
    }

    public static String encode(FeedbackScope scope, boolean repositoryWide, long lastId) {
        return ListingCursor.encode(lastId, null, scope, listing(scope, repositoryWide));
    }

    /** @return the id to continue below; throws when the token is not a cursor of this listing */
    public static long decode(String token, FeedbackScope scope, boolean repositoryWide) {
        return ListingCursor.decode(token, null, scope, listing(scope, repositoryWide))
                .orElseThrow(() -> new FeedbackRejectedException("invalid-cursor",
                        LocalizedText.of("feedback.rejected.invalidCursor")));
    }

    private static String listing(FeedbackScope scope, boolean repositoryWide) {
        return repositoryWide ? "repository" : "pr:" + scope.prNumber();
    }
}
