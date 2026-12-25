package org.remus.giteabot.prworkflow.agentreview;

import org.remus.giteabot.prworkflow.WorkflowParamName;
import org.remus.giteabot.prworkflow.agentreview.model.AgentReviewLearningMode;
import org.remus.giteabot.prworkflow.agentreview.model.InlineCommentMode;

/**
 * Compile-time-safe parameter keys for {@link AgentReviewWorkflow}.
 */
public enum AgentReviewParam implements WorkflowParamName {

    /** Opt-in progress comments for review and clarification runs. */
    ENABLE_PROGRESS_COMMENTS("enableProgressComments"),

    /**
     * When true, the workflow may post a formal PR review decision. The decision itself is computed
     * from the persisted findings and the thresholds below — it is never asked of the model.
     */
    ENABLE_FORMAL_REVIEW_DECISION("enableFormalReviewDecision"),

    /** What is posted on the changed lines; see {@link InlineCommentMode}. */
    INLINE_COMMENTS("inlineComments"),

    /** Maximum allowed number of BLOCKER findings for a formal APPROVE decision. */
    BLOCKER_THRESHOLD("blockerThreshold"),

    /** Maximum allowed number of MEDIUM findings for a formal APPROVE decision. */
    MEDIUM_THRESHOLD("mediumThreshold"),

    /** Maximum allowed number of LOW findings for a formal APPROVE decision. */
    LOW_THRESHOLD("lowThreshold"),

    /**
     * Accept agentic-review feedback and retain supplemental learning evidence. Structured review
     * generation and rendering do not depend on it.
     */
    FEEDBACK_ENABLED("feedbackEnabled"),

    /**
     * How lessons are created and used: {@code OFF} or {@code CURATED}. See
     * {@link AgentReviewLearningMode}.
     */
    LEARNING_MODE("learningMode"),

    /**
     * Accounts allowed to propose, activate and disable lessons, one per line. Empty grants nobody;
     * permission to give feedback is not authority to set repository policy.
     */
    LEARNING_MAINTAINERS("learningMaintainers");

    private final String key;

    AgentReviewParam(String key) {
        this.key = key;
    }

    @Override
    public String key() {
        return key;
    }
}


