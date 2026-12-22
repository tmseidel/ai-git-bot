package org.remus.giteabot.workflowrun;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.remus.giteabot.workflowrun.entity.WorkflowRun;
import org.remus.giteabot.workflowrun.model.CancelOutcome;
import org.remus.giteabot.workflowrun.model.RunStatus;
import org.remus.giteabot.workflowrun.model.WorkflowRunCancelRequested;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Cancels a single workflow run on an operator's request (the Workflow runs page, #764).
 *
 * <p>The requests are kept in memory, shared between the request threads and the threads the runs
 * execute on; they need not survive a restart, which ends every run anyway. A queued run is also
 * stored as cancelled at once (it never calls the AI); a running run stops at its next round
 * boundary ({@link WorkflowRunCancelledException#throwIfRequested}) and is stored as cancelled when
 * it ends. A second request, one from another tab or one for a run that has ended changes
 * nothing.</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class WorkflowRunCancellationService {

    private final WorkflowRunRepository runRepository;
    private final ApplicationEventPublisher eventPublisher;

    /** Runs an operator asked to cancel that have not ended yet. */
    private final Set<Long> requested = ConcurrentHashMap.newKeySet();

    /** Cancels the run with {@code runId}, or asks it to stop; see {@link CancelOutcome}. */
    public CancelOutcome cancel(long runId) {
        Optional<WorkflowRun> run = runRepository.findById(runId);
        if (run.isEmpty()) {
            return CancelOutcome.NOT_FOUND;
        }
        if (!RunStatus.ACTIVE.contains(run.get().getState())) {
            return CancelOutcome.FINISHED;
        }
        if (!requested.add(runId)) {
            return CancelOutcome.ALREADY_REQUESTED;
        }
        CancelOutcome outcome;
        if (runRepository.cancelQueued(runId, Instant.now()) > 0) {
            log.info("Workflow run {} was cancelled by an operator while it was queued", runId);
            outcome = CancelOutcome.CANCELLED;
        } else if (runRepository.findById(runId).map(WorkflowRun::getState).orElse(null) == RunStatus.RUNNING) {
            log.info("Cancellation of workflow run {} was requested by an operator", runId);
            outcome = CancelOutcome.REQUESTED;
        } else {
            // Ended in the meantime.
            requested.remove(runId);
            return CancelOutcome.FINISHED;
        }
        eventPublisher.publishEvent(new WorkflowRunCancelRequested(runId));
        return outcome;
    }

    /** Whether an operator asked to cancel the run with {@code runId} (and it has not ended yet). */
    public boolean isRequested(Long runId) {
        return runId != null && requested.contains(runId);
    }

    /** The runs whose cancellation was requested and that have not ended yet. */
    public Set<Long> requestedRunIds() {
        return Set.copyOf(requested);
    }

    /** The run has ended: its request, if any, is no longer needed. */
    public void runEnded(Long runId) {
        if (runId != null) {
            requested.remove(runId);
        }
    }
}
