package org.remus.giteabot.mcpserver.model;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonUnwrapped;

/**
 * Result of {@code get_interaction_payload}: a window of one part of an interaction's raw payload.
 * An interaction recorded without payloads has {@code captured: false} and no window. A payload as
 * long as the capture limit was probably cut when it was captured ({@code cutAtCapture}); the cut
 * leaves no marker, so this is the only sign of it.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record InteractionPayload(long interactionId,
                                 Long runId,
                                 PayloadPart part,
                                 Boolean captured,
                                 Boolean cutAtCapture,
                                 Integer captureLimit,
                                 @JsonUnwrapped TextWindow window) {

    /** The payload of an interaction recorded without one. */
    public static InteractionPayload notCaptured(long interactionId, Long runId, PayloadPart part) {
        return new InteractionPayload(interactionId, runId, part, false, null, null, null);
    }

    /** A window of {@code text}, stored with payloads cut at {@code captureLimit} ({@code 0}: not cut). */
    public static InteractionPayload of(long interactionId, Long runId, PayloadPart part, String text,
                                        int captureLimit, int offset, int limit) {
        boolean cut = captureLimit > 0 && text.length() >= captureLimit;
        return new InteractionPayload(interactionId, runId, part, null, cut ? true : null, cut ? captureLimit : null,
                TextWindow.of(text, offset, limit));
    }
}
