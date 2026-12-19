package org.remus.giteabot.prworkflow.maintenance.model;

/**
 * A reference of an {@code @bot fix} command that is not fixed, with the (localized) reason the
 * reply shows — not a finding reference, or no published finding with it on this pull request.
 */
public record RefusedReference(String reference, String reason) {
}
