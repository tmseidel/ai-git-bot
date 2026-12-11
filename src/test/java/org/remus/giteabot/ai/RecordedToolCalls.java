package org.remus.giteabot.ai;

import java.util.ArrayList;
import java.util.List;

/** Collects the tool calls that {@link ToolCallAudit} reports to a persisted audit run. */
public final class RecordedToolCalls {

    private RecordedToolCalls() {
    }

    /**
     * Opens an audit run for {@code workflow} on this thread, persisted with a current AI interaction,
     * and returns the live list of tool calls reported to it; callers clear {@link AiAuditContext}.
     */
    public static List<AuditRun.ToolCallRecord> openRun(String workflow) {
        List<AuditRun.ToolCallRecord> records = new ArrayList<>();
        AuditRun run = AiAuditContext.openRun(workflow, null, new AuditRun.Sink() {
            @Override
            public Long runStarted(AuditRun started) {
                return 1L;
            }

            @Override
            public void runFinished(AuditRun finished) {
            }

            @Override
            public void toolCallFinished(AuditRun current, AuditRun.ToolCallRecord record) {
                records.add(record);
            }
        });
        run.beginAttempt();
        run.setInteractionId(10L);
        return records;
    }
}
