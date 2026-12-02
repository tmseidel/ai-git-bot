package org.remus.giteabot.security.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.remus.giteabot.security.model.ImpactClassification;
import org.remus.giteabot.security.model.ImpactDecider;

import java.time.Instant;

/**
 * The classification of one vulnerability at one location for one {@code cve-impact} output. Its
 * public reference is {@code <output reference>-V<ordinal>}, e.g. {@code O1234-V3}. The PR comment
 * is rendered from these rows only.
 */
@Data
@NoArgsConstructor
@Entity
@Table(name = "cve_impact_entries",
        uniqueConstraints = @UniqueConstraint(name = "uk_cve_impact_entries_ordinal",
                columnNames = {"workflow_output_id", "ordinal"}))
public class CveImpactEntry {

    public static final int MAX_REASONING_CHARS = 800;

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "workflow_output_id", nullable = false)
    private Long workflowOutputId;

    @Column(nullable = false)
    private int ordinal;

    @Column(name = "vulnerability_id", nullable = false)
    private Long vulnerabilityId;

    @Column(name = "base_occurrence_id")
    private Long baseOccurrenceId;

    @Column(name = "head_occurrence_id")
    private Long headOccurrenceId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    private ImpactClassification classification;

    @Enumerated(EnumType.STRING)
    @Column(name = "decided_by", nullable = false, length = 16)
    private ImpactDecider decidedBy;

    @Column(length = MAX_REASONING_CHARS)
    private String reasoning;

    /** JSON array of {@code {path, line, side}} evidence locations (AI verdicts only). */
    @Column(name = "evidence_json", columnDefinition = "TEXT")
    private String evidenceJson;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @PrePersist
    void prePersist() {
        if (createdAt == null) {
            createdAt = Instant.now();
        }
    }
}
