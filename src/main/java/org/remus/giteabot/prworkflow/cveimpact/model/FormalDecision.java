package org.remus.giteabot.prworkflow.cveimpact.model;

import org.remus.giteabot.repository.model.PostReviewAction;
import org.remus.giteabot.security.model.VulnerabilitySeverity;

import java.util.List;

/**
 * The review action of one run.
 *
 * @param action      {@code NONE}: a plain comment (or none); {@code REQUEST_CHANGES}: an affected
 *                    finding at or above {@code minSeverity}; {@code APPROVE}: lifts the change
 *                    request of an earlier run that this commit no longer warrants
 * @param blocking    the references of the affected findings at or above {@code minSeverity}
 * @param minSeverity the {@code decisionMinSeverity} the decision was taken with
 */
public record FormalDecision(PostReviewAction action, List<String> blocking, VulnerabilitySeverity minSeverity) {

    public static FormalDecision none(VulnerabilitySeverity minSeverity) {
        return new FormalDecision(PostReviewAction.NONE, List.of(), minSeverity);
    }
}
