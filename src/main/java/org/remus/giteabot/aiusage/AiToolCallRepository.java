package org.remus.giteabot.aiusage;

import org.remus.giteabot.aiusage.entity.AiToolCall;
import org.remus.giteabot.aiusage.model.ToolCallRow;
import org.remus.giteabot.aiusage.model.ToolTotals;
import org.remus.giteabot.workflowrun.model.RunStatus;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collection;
import java.util.List;

public interface AiToolCallRepository extends JpaRepository<AiToolCall, Long> {

    /** The tool calls of one interaction, in order. */
    List<AiToolCall> findByInteraction_IdOrderBySequence(Long interactionId);

    /** The tool calls of the given runs, in interaction and sequence order (export). */
    @Query("select t from AiToolCall t where t.interaction.workflowRun.id in :runIds "
            + "order by t.interaction.id, t.sequence")
    List<AiToolCall> findByRunIds(@Param("runIds") Collection<Long> runIds);

    /** The tool calls of one run without their arguments, in interaction and sequence order. */
    @Query("select new org.remus.giteabot.aiusage.model.ToolCallRow(t.id, t.interaction.id, t.sequence, t.source, "
            + "t.toolName, t.success, t.durationMs, t.errorMessage) from AiToolCall t "
            + "where t.interaction.workflowRun.id = :runId order by t.interaction.id, t.sequence")
    List<ToolCallRow> findRowsByRunId(@Param("runId") Long runId);

    /** A page of the tool calls of one run, in interaction and sequence order. */
    @Query(value = "select t from AiToolCall t where t.interaction.workflowRun.id = :runId "
            + "order by t.interaction.id, t.sequence",
            countQuery = "select count(t) from AiToolCall t where t.interaction.workflowRun.id = :runId")
    Page<AiToolCall> findPageByRunId(@Param("runId") Long runId, Pageable pageable);

    /** Tool call totals per interaction of the given runs; interactions without tool calls are missing. */
    @Query("select new org.remus.giteabot.aiusage.model.ToolTotals(t.interaction.id, count(t), "
            + "sum(case when t.success = false then 1L else 0L end), coalesce(sum(t.durationMs), 0L)) "
            + "from AiToolCall t where t.interaction.workflowRun.id in :runIds group by t.interaction.id")
    List<ToolTotals> totalsByInteraction(@Param("runIds") Collection<Long> runIds);

    /** Deletes the tool calls of every run in one of {@code states}. */
    @Modifying
    @Transactional
    @Query("delete from AiToolCall t where t.interaction.id in (select i.id from AiInteraction i "
            + "where i.workflowRun.id in (select r.id from WorkflowRun r where r.state in :states))")
    void deleteAllOfRunsIn(@Param("states") Collection<RunStatus> states);
}
