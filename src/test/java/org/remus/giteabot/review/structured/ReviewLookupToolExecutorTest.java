package org.remus.giteabot.review.structured;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.remus.giteabot.ai.AiAuditContext;
import org.remus.giteabot.ai.AuditRun;
import org.remus.giteabot.ai.RecordedToolCalls;
import org.remus.giteabot.review.structured.model.ReviewLookupInvocation;
import org.remus.giteabot.review.structured.model.ReviewToolCall;
import tools.jackson.databind.ObjectMapper;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Review lookups are recorded as tool calls of the current AI interaction. */
class ReviewLookupToolExecutorTest {

    private final PublishedReviewLookup lookup = mock(PublishedReviewLookup.class);
    private final ReviewLookupToolExecutor executor = new ReviewLookupToolExecutor(lookup);

    @AfterEach
    void tearDown() {
        AiAuditContext.clear();
    }

    @Test
    void lookupsAreRecordedWithTheirOutcome() {
        when(lookup.list(1L, 2L, "owner", "repo", 3L)).thenReturn("[]");
        ReviewLookupInvocation invocation = new ReviewLookupInvocation(1L, 2L, "owner", "repo", 3L, () -> false);
        List<AuditRun.ToolCallRecord> records = RecordedToolCalls.openRun("agentic-review");

        assertTrue(executor.execute(invocation, ReviewToolCall.of(ReviewLookupToolExecutor.LOOKUP,
                new ObjectMapper().createObjectNode())).success());
        assertFalse(executor.execute(null, ReviewToolCall.of(ReviewLookupToolExecutor.LOOKUP, null)).success());

        assertEquals(2, records.size());
        assertEquals(ReviewLookupToolExecutor.LOOKUP, records.get(0).toolName());
        assertTrue(records.get(0).success());
        assertFalse(records.get(1).success());
        assertEquals("Review lookup is not available in this run", records.get(1).errorMessage());
    }
}
