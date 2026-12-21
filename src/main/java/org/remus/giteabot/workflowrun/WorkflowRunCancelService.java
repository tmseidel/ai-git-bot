package org.remus.giteabot.workflowrun;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.remus.giteabot.notification.WorkflowRunCancelNotices;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;

/**
 * Stops one workflow run from the Workflow runs page.
 *
 * <p>The request arrives on the web thread, while the run executes on its own. It is therefore
 * recorded on the run's stored row ({@link org.remus.giteabot.workflowrun.model.RunStatus#CANCELLED}),
 * which is what the running agent loop polls at its round boundaries
 * ({@code AiAuditContext.isCancellationRequested()}): the AI call in flight and the tool calls of
 * the current round still finish, the loop then unwinds and the workflow publishes nothing further.
 * A run that is still {@code QUEUED} never gets a slot at all.</p>
 *
 * <p>The request is idempotent: only a run in one of {@link
 * org.remus.giteabot.workflowrun.model.RunStatus#ACTIVE} changes, so a double click, a second
 * browser tab or a cancel arriving after the run ended leaves the row exactly as it is.</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class WorkflowRunCancelService {

    /** What a cancel request did. */
    public enum Outcome {
        /** The run was still active and is cancelled now. */
        CANCELLED,
        /** The run had already ended: its state was left alone. */
        ALREADY_FINISHED,
        /** No run has this id. */
        NOT_FOUND
    }

    private final WorkflowRunRepository runRepository;
    private final WorkflowRunCancelNotices cancelNotices;

    /**
     * Asks the run {@code runId} to stop: an active run becomes {@code CANCELLED} right away with
     * its end time and no error message, and the issue or pull request the run works on gets a
     * short comment saying so — a cancelled run publishes nothing else.
     *
     * @return whether this request cancelled the run, the run had already ended, or it does not exist
     */
    @Transactional
    public Outcome cancel(long runId) {
        if (runRepository.cancel(runId, Instant.now()) > 0) {
            log.info("Workflow run {} cancelled by the operator: it stops at its next round boundary", runId);
            // Best-effort: the notice never undoes the cancellation.
            runRepository.findById(runId).ifPresent(cancelNotices::post);
            return Outcome.CANCELLED;
        }
        if (runRepository.existsById(runId)) {
            log.debug("Cancel request for workflow run {} changed nothing: it had already ended", runId);
            return Outcome.ALREADY_FINISHED;
        }
        return Outcome.NOT_FOUND;
    }
}
