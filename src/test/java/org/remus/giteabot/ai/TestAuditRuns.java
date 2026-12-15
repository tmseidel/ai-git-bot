package org.remus.giteabot.ai;

import org.remus.giteabot.ai.model.AuditTrigger;

/** Opens audit runs in tests without storing them. */
public final class TestAuditRuns {

    private static final AuditRun.Sink NOT_STORED = new AuditRun.Sink() {
        @Override
        public Long runStarted(AuditRun run) {
            return null;
        }

        @Override
        public void runFinished(AuditRun run) {
        }

        @Override
        public void toolCallFinished(AuditRun run, AuditRun.ToolCallRecord record) {
        }
    };

    private TestAuditRuns() {
    }

    /**
     * Opens a run on this thread that is not stored: it counts rounds and attempts but records
     * nothing until a test {@link AuditRun#attach attaches} a sink of its own.
     */
    public static AuditRun openUnstored(String workflowType, AuditTrigger trigger) {
        return AiAuditContext.openRun(workflowType, trigger, NOT_STORED);
    }
}
