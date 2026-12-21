package org.remus.giteabot.workflowrun;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.remus.giteabot.notification.WorkflowRunCancelNotices;
import org.remus.giteabot.workflowrun.entity.WorkflowRun;

import java.time.Instant;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class WorkflowRunCancelServiceTest {

    @Mock private WorkflowRunRepository runRepository;
    @Mock private WorkflowRunCancelNotices cancelNotices;

    @Test
    void cancellingAnActiveRun_marksItCancelledAndPostsTheNotice() {
        WorkflowRunCancelService service = new WorkflowRunCancelService(runRepository, cancelNotices);
        WorkflowRun run = new WorkflowRun();
        run.setId(42L);
        when(runRepository.cancel(eq(42L), any(Instant.class))).thenReturn(1);
        when(runRepository.findById(42L)).thenReturn(Optional.of(run));

        assertEquals(WorkflowRunCancelService.Outcome.CANCELLED, service.cancel(42L));

        verify(cancelNotices).post(run);
    }

    @Test
    void cancellingAFinishedRun_changesNothingAndPostsNoNotice() {
        WorkflowRunCancelService service = new WorkflowRunCancelService(runRepository, cancelNotices);
        when(runRepository.cancel(eq(42L), any(Instant.class))).thenReturn(0);
        when(runRepository.existsById(42L)).thenReturn(true);

        assertEquals(WorkflowRunCancelService.Outcome.ALREADY_FINISHED, service.cancel(42L));

        verifyNoInteractions(cancelNotices);
    }

    @Test
    void cancellingAnUnknownRun_reportsNotFound() {
        WorkflowRunCancelService service = new WorkflowRunCancelService(runRepository, cancelNotices);
        when(runRepository.cancel(eq(404L), any(Instant.class))).thenReturn(0);
        when(runRepository.existsById(404L)).thenReturn(false);

        assertEquals(WorkflowRunCancelService.Outcome.NOT_FOUND, service.cancel(404L));

        verifyNoInteractions(cancelNotices);
    }
}
