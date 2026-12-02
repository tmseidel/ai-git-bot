package org.remus.giteabot.learning;

import org.remus.giteabot.learning.feedback.model.FeedbackScope;
import org.remus.giteabot.util.Digests;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.OptionalLong;

/**
 * Opaque continuation token shared by the learning listings ({@code feedback list},
 * {@code learning list}).
 *
 * <p>The token carries the last row id of a page plus a fingerprint of the listing it belongs to:
 * integration, bot, repository and a listing-specific part (pull request, state filter, …). A cursor
 * copied into another listing is refused instead of silently continuing it. Queries stay scoped
 * either way; the fingerprint only makes the mismatch explicit.</p>
 */
public final class ListingCursor {

    private static final String VERSION = "v1";
    private static final int FINGERPRINT_CHARS = 16;

    private ListingCursor() {
    }

    /**
     * @param kind    distinguishes listings over the same scope and is part of the fingerprint;
     *                {@code null} adds nothing. Each caller passes what its pre-{@code ListingCursor}
     *                fingerprint contained, so issued tokens stay valid: {@code null} for feedback
     *                cursors, {@code "lessons"} for lesson cursors
     * @param listing the listing-specific part of the identity
     */
    public static String encode(long lastId, String kind, FeedbackScope scope, String listing) {
        String raw = lastId + "." + fingerprint(kind, scope, listing);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
    }

    /** The id to continue below; empty when {@code token} is not a cursor of this listing. */
    public static OptionalLong decode(String token, String kind, FeedbackScope scope, String listing) {
        String raw;
        try {
            raw = new String(Base64.getUrlDecoder().decode(token), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            return OptionalLong.empty();
        }
        int dot = raw.indexOf('.');
        if (dot <= 0 || !raw.substring(dot + 1).equals(fingerprint(kind, scope, listing))) {
            return OptionalLong.empty();
        }
        try {
            long id = Long.parseLong(raw.substring(0, dot));
            return id > 0 ? OptionalLong.of(id) : OptionalLong.empty();
        } catch (NumberFormatException e) {
            return OptionalLong.empty();
        }
    }

    private static String fingerprint(String kind, FeedbackScope scope, String listing) {
        List<String> identity = new ArrayList<>();
        identity.add(VERSION);
        if (kind != null) {
            identity.add(kind);
        }
        identity.add(String.valueOf(scope.gitIntegrationId()));
        identity.add(String.valueOf(scope.botId()));
        identity.add(lower(scope.repoOwner()));
        identity.add(lower(scope.repoName()));
        identity.add(listing);
        return Digests.sha256Hex(String.join("|", identity)).substring(0, FINGERPRINT_CHARS);
    }

    private static String lower(String value) {
        return value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
    }
}
