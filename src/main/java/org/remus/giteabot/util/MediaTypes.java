package org.remus.giteabot.util;

import org.springframework.http.MediaType;

/** Lenient media-type parsing for content types reported by remote APIs. */
public final class MediaTypes {

    private MediaTypes() {
    }

    /** The parsed {@code contentType}; {@code application/octet-stream} when it is missing or malformed. */
    public static MediaType parseOrOctetStream(String contentType) {
        if (contentType == null || contentType.isBlank()) {
            return MediaType.APPLICATION_OCTET_STREAM;
        }
        try {
            return MediaType.parseMediaType(contentType);
        } catch (RuntimeException e) {
            return MediaType.APPLICATION_OCTET_STREAM;
        }
    }
}
