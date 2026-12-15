package org.remus.giteabot.prworkflow.agentreview;

import org.remus.giteabot.prworkflow.WorkflowCancelledException;

/**
 * An agentic-review run cancelled because commits were pushed to the pull request while it ran
 * (#692). The finalized review describes a revision the pull request no longer has, so it is
 * stored but not posted; the pull request gets a short notice instead and the run ends as
 * cancelled, not as a success. No new review is started: the pull request is evidently still
 * changing, and a review can be requested once it is ready.
 */
public class HeadMovedException extends WorkflowCancelledException {

    public HeadMovedException(String message) {
        super(message);
    }
}
