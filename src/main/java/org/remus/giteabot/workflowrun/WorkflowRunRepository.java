package org.remus.giteabot.workflowrun;

import org.remus.giteabot.workflowrun.entity.WorkflowRun;
import org.remus.giteabot.workflowrun.model.BotOption;
import org.remus.giteabot.workflowrun.model.RunStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface WorkflowRunRepository extends JpaRepository<WorkflowRun, Long>,
        JpaSpecificationExecutor<WorkflowRun> {

    /**
     * The repositories that have runs, as {@code owner/name} paths (filter options). Runs that
     * split the same path differently into owner and name are one project.
     */
    @Query("select distinct concat(r.repoOwner, '/', r.repoName) from WorkflowRun r "
            + "where r.repoOwner is not null and r.repoName is not null order by 1")
    List<String> findProjects();

    /** The workflow types that have runs (filter options). */
    @Query("select distinct r.workflowType from WorkflowRun r order by r.workflowType")
    List<String> findWorkflowTypes();

    /** The bots that have runs (filter options). */
    @Query("select distinct new org.remus.giteabot.workflowrun.model.BotOption(r.botId, r.botName) from WorkflowRun r "
            + "where r.botId is not null order by r.botName")
    List<BotOption> findBots();

    /** How many runs are in {@code state}. */
    long countByState(RunStatus state);

    /** The state of one run, or empty when it does not exist. */
    @Query("select r.state from WorkflowRun r where r.id = :id")
    Optional<RunStatus> findStateById(@Param("id") Long id);

    /**
     * Ends a run. A run the operator cancelled keeps {@link RunStatus#CANCELLED} and its end time,
     * so a workflow unwinding after the cancellation cannot rewrite its state or add an error.
     */
    @Modifying
    @Transactional
    @Query("update WorkflowRun r set r.state = :state, r.endedAt = :endedAt, r.errorMessage = :errorMessage, "
            + "r.roundLimitReached = :roundLimitReached where r.id = :id "
            + "and r.state <> org.remus.giteabot.workflowrun.model.RunStatus.CANCELLED")
    void finish(@Param("id") Long id, @Param("state") RunStatus state, @Param("endedAt") Instant endedAt,
                @Param("errorMessage") String errorMessage, @Param("roundLimitReached") boolean roundLimitReached);

    /**
     * Cancels a run the operator stopped: {@link RunStatus#CANCELLED} with its end time and no error
     * message. A run that already ended is left alone, so a repeated request changes nothing.
     *
     * @return the number of runs changed: {@code 1} when the run was active and is cancelled now,
     *         {@code 0} when it had already ended (or does not exist)
     */
    @Modifying
    @Transactional
    @Query("update WorkflowRun r set r.state = org.remus.giteabot.workflowrun.model.RunStatus.CANCELLED, "
            + "r.endedAt = :endedAt, r.errorMessage = null "
            + "where r.id = :id and r.state in (org.remus.giteabot.workflowrun.model.RunStatus.QUEUED, "
            + "org.remus.giteabot.workflowrun.model.RunStatus.RUNNING)")
    int cancel(@Param("id") Long id, @Param("endedAt") Instant endedAt);

    /** A running run has to wait for its AI integration's slot: it is queued from {@code queuedAt} on. */
    @Modifying
    @Transactional
    @Query("update WorkflowRun r set r.state = org.remus.giteabot.workflowrun.model.RunStatus.QUEUED, "
            + "r.queuedAt = :queuedAt "
            + "where r.id = :id and r.state = org.remus.giteabot.workflowrun.model.RunStatus.RUNNING")
    void queue(@Param("id") Long id, @Param("queuedAt") Instant queuedAt);

    /** A queued run got its AI integration's slot: it is running from {@code startedAt} on. */
    @Modifying
    @Transactional
    @Query("update WorkflowRun r set r.state = org.remus.giteabot.workflowrun.model.RunStatus.RUNNING, "
            + "r.startedAt = :startedAt "
            + "where r.id = :id and r.state = org.remus.giteabot.workflowrun.model.RunStatus.QUEUED")
    void admit(@Param("id") Long id, @Param("startedAt") Instant startedAt);

    /** Marks every run in one of {@code states} as failed (startup recovery: {@link RunStatus#ACTIVE}). */
    @Modifying
    @Transactional
    @Query("update WorkflowRun r set r.state = org.remus.giteabot.workflowrun.model.RunStatus.ERROR, "
            + "r.endedAt = :endedAt, r.errorMessage = :message where r.state in :states")
    int failAllIn(@Param("states") Collection<RunStatus> states, @Param("endedAt") Instant endedAt,
                  @Param("message") String message);

    /** Deletes every run in one of {@code states}. Their interactions and tool calls must be deleted first. */
    @Modifying
    @Transactional
    @Query("delete from WorkflowRun r where r.state in :states")
    void deleteAllIn(@Param("states") Collection<RunStatus> states);
}
