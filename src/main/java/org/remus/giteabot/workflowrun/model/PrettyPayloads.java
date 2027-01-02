package org.remus.giteabot.workflowrun.model;

/**
 * The request and response of one AI interaction for the Pretty view (#788).
 *
 * @param request              the request as sent to the provider
 * @param response             the response as received
 * @param maxRawPayloadLength  the length at which payloads are cut when stored, 0 when they are kept in full
 */
public record PrettyPayloads(PrettyPayload request, PrettyPayload response, int maxRawPayloadLength) {
}
