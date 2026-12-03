package org.remus.giteabot.security.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.remus.giteabot.repository.model.PostReviewAction;
import org.remus.giteabot.security.model.ReportFormat;
import org.remus.giteabot.security.model.ScanStatus;

import java.time.Instant;

/**
 * One uploaded scan report: the scanner, the pull request head commit and branch it covers, and its
 * findings count. The findings themselves are {@link VulnerabilityOccurrence} rows. Scope columns
 * are plain ids like on {@code workflow_outputs}. A commit's figures are those of its latest scan:
 * the scanner's database grows, so a later scan of the same commit can find more.
 */
@Data
@NoArgsConstructor
@Entity
@Table(name = "security_scans",
        uniqueConstraints = @UniqueConstraint(name = "uk_security_scans_run",
                columnNames = {"pr_workflow_run_id"}),
        indexes = {
                @Index(name = "idx_security_scans_received", columnList = "received_at"),
                @Index(name = "idx_security_scans_branch",
                        columnList = "git_integration_id, repo_owner, repo_name, branch")
        })
public class SecurityScan {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "git_integration_id", nullable = false)
    private Long gitIntegrationId;

    @Column(name = "bot_id", nullable = false)
    private Long botId;

    @Column(name = "repo_owner", nullable = false)
    private String repoOwner;

    @Column(name = "repo_name", nullable = false)
    private String repoName;

    @Column(name = "provider_repository_id", length = 255)
    private String providerRepositoryId;

    @Column(name = "pr_number")
    private Long prNumber;

    @Column(name = "pr_workflow_run_id")
    private Long prWorkflowRunId;

    /** The output (PR comment) rendered from this scan; set once the assessment ran. */
    @Column(name = "workflow_output_id")
    private Long workflowOutputId;

    /** The scanned branch: the pull request's head branch (grouping key of the statistics). */
    @Column(length = 255)
    private String branch;

    /** The scanned commit: the pull request's head commit pinned by the run. */
    @Column(name = "commit_sha", length = 64)
    private String commitSha;

    @Column(name = "reported_commit_sha", length = 64)
    private String reportedCommitSha;

    /** Whether the report names the expected commit; {@code null} when it names none. */
    @Column(name = "commit_matches")
    private Boolean commitMatches;

    @Column(name = "tool_name", length = 128)
    private String toolName;

    @Column(name = "tool_version", length = 64)
    private String toolVersion;

    @Enumerated(EnumType.STRING)
    @Column(name = "report_format", nullable = false, length = 16)
    private ReportFormat reportFormat;

    @Column(name = "report_digest", nullable = false, length = 64)
    private String reportDigest;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private ScanStatus status;

    /**
     * The formal review action posted for this scan by the cve-impact workflow ({@code REQUEST_CHANGES}
     * or {@code APPROVE}); {@code null} when none was posted.
     */
    @Enumerated(EnumType.STRING)
    @Column(name = "formal_decision", length = 16)
    private PostReviewAction formalDecision;

    @Column(name = "finding_count", nullable = false)
    private int findingCount;

    @Column(name = "skipped_count", nullable = false)
    private int skippedCount;

    @Column(name = "scanned_at")
    private Instant scannedAt;

    @Column(name = "received_at", nullable = false)
    private Instant receivedAt;

    @PrePersist
    void prePersist() {
        if (receivedAt == null) {
            receivedAt = Instant.now();
        }
    }
}
