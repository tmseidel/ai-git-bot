package org.remus.giteabot.workflowrun.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.remus.giteabot.ai.model.TriggerKind;
import org.remus.giteabot.workflowrun.model.RunStatus;

import java.time.Instant;

/**
 * One triggered workflow (a review, an Issue Writer run, ...) and the totals of the AI
 * interactions it made. Every {@link org.remus.giteabot.aiusage.entity.AiInteraction} belongs to
 * exactly one run.
 *
 * <p>Bot, integration and repository are stored as plain names (with a soft {@code botId}), so
 * a run stays readable after the bot or an integration is deleted. Only facts about the run itself
 * are stored; its totals (rounds, tokens, tool calls, model and tool time) are computed from its
 * interactions and tool calls.</p>
 */
@Data
@NoArgsConstructor
@Entity
@Table(name = "workflow_run")
public class WorkflowRun {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "workflow_type", nullable = false, length = 64)
    private String workflowType;

    @Column(name = "bot_id")
    private Long botId;

    @Column(name = "bot_name")
    private String botName;

    @Column(name = "ai_integration_name")
    private String aiIntegrationName;

    @Column(name = "git_integration_name")
    private String gitIntegrationName;

    @Column(name = "repo_owner")
    private String repoOwner;

    @Column(name = "repo_name")
    private String repoName;

    @Enumerated(EnumType.STRING)
    @Column(name = "trigger_kind", length = 32)
    private TriggerKind triggerKind;

    @Column(name = "trigger_number")
    private Long triggerNumber;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private RunStatus state = RunStatus.RUNNING;

    @Column(name = "error_message", length = 2000)
    private String errorMessage;

    /**
     * When the run started: its first AI interaction, or the moment it got its AI integration's
     * slot after waiting. While the run is {@link RunStatus#QUEUED}, when the wait began.
     */
    @Column(name = "started_at", nullable = false)
    private Instant startedAt;

    /** When the run began to wait for a slot of its AI integration; {@code null} if it never waited. */
    @Column(name = "queued_at")
    private Instant queuedAt;

    @Column(name = "ended_at")
    private Instant endedAt;

    /** An agent loop of this run ran out of rounds before the model finished. */
    @Column(name = "round_limit_reached", nullable = false)
    private boolean roundLimitReached;
}
