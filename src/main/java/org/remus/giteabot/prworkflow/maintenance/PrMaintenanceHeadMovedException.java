package org.remus.giteabot.prworkflow.maintenance;

import org.remus.giteabot.prworkflow.WorkflowCancelledException;

/**
 * A pr-maintenance run cancelled because commits were pushed to the pull request's head branch
 * while it merged or fixed review findings: the commit was built on a revision the branch no
 * longer has, so nothing is pushed, the pull request gets a short notice and the run ends as
 * cancelled.
 */
public class PrMaintenanceHeadMovedException extends WorkflowCancelledException {

    public PrMaintenanceHeadMovedException(String message) {
        super(message);
    }
}
