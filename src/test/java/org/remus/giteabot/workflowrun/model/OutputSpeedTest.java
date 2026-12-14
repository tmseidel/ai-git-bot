package org.remus.giteabot.workflowrun.model;

import org.junit.jupiter.api.Test;
import org.remus.giteabot.aiusage.model.InteractionRow;
import org.remus.giteabot.aiusage.model.ToolTotals;
import org.remus.giteabot.workflowrun.entity.WorkflowRun;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.offset;

class OutputSpeedTest {

    private static final Instant STARTED = Instant.parse("2026-11-20T08:30:00Z");

    @Test
    void outputTokensDividedByTheRequestTime() {
        assertThat(OutputSpeed.tokensPerSecond(500, 10_000)).isEqualTo(50.0);
        assertThat(OutputSpeed.tokensPerSecond(1, 3)).isCloseTo(333.33, offset(0.01));
    }

    @Test
    void unknownWithoutOutputTokensOrRequestTime() {
        assertThat(OutputSpeed.tokensPerSecond(0, 10_000)).isNull();
        assertThat(OutputSpeed.tokensPerSecond(500, 0)).isNull();
    }

    @Test
    void attemptHasNoSpeedWhileRunningOrWhenFailed() {
        assertThat(attempt(RunStatus.SUCCEEDED, 2_000L, 100).row().outputTokensPerSecond()).isEqualTo(50.0);
        assertThat(attempt(RunStatus.RUNNING, null, 0).row().outputTokensPerSecond()).isNull();
        assertThat(attempt(RunStatus.ERROR, 500L, 0).row().outputTokensPerSecond()).isNull();
    }

    /** Failed and running attempts produced no output: their time would only lower the run's figure. */
    @Test
    void runSpeedCoversOnlyCompletedAttempts() {
        RunView run = RunView.of(run(), List.of(
                attempt(RunStatus.ERROR, 30_000L, 0),
                attempt(RunStatus.SUCCEEDED, 2_000L, 100),
                attempt(RunStatus.SUCCEEDED, 8_000L, 400),
                attempt(RunStatus.RUNNING, null, 0)), null, STARTED);

        assertThat(run.outputTokensPerSecond()).isEqualTo(50.0);
    }

    @Test
    void runWithoutCompletedAttemptsHasNoSpeed() {
        RunView run = RunView.of(run(), List.of(attempt(RunStatus.ERROR, 500L, 0)), null, STARTED);

        assertThat(run.outputTokensPerSecond()).isNull();
    }

    private static WorkflowRun run() {
        WorkflowRun run = new WorkflowRun();
        run.setState(RunStatus.SUCCEEDED);
        run.setStartedAt(STARTED);
        run.setEndedAt(STARTED.plusSeconds(60));
        return run;
    }

    private static AttemptView attempt(RunStatus status, Long durationMs, long outputTokens) {
        InteractionRow row = new InteractionRow(1L, 1L, 1, 1, "ai", status, STARTED, durationMs,
                null, 100, outputTokens, 0, 0, null);
        return new AttemptView(row, ToolTotals.none(1L), false);
    }
}
