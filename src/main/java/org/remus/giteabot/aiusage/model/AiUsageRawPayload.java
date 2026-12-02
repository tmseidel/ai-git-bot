package org.remus.giteabot.aiusage.model;

import org.remus.giteabot.aiusage.entity.AiInteraction;

/** The raw request and response of one {@link AiInteraction}; either may be {@code null}. */
public record AiUsageRawPayload(String rawRequest, String rawResponse) {
}
