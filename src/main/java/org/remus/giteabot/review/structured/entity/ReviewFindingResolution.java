package org.remus.giteabot.review.structured.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.NoArgsConstructor;
import lombok.ToString;

import java.time.Instant;

/**
 * A finding of the previous review that a follow-up review declared resolved at the reviewed
 * head, with the agent's reason. A previous finding is either resolved here or carried over by a
 * finding of the follow-up ({@link ReviewFinding#getContinuesFindingId()}), never both.
 */
@Data
@NoArgsConstructor
@Entity
@Table(name = "review_finding_resolutions",
        uniqueConstraints = @UniqueConstraint(name = "uk_review_finding_resolutions",
                columnNames = {"review_id", "previous_finding_id"}))
public class ReviewFindingResolution {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "review_id", nullable = false)
    @ToString.Exclude
    @EqualsAndHashCode.Exclude
    private ReviewRecord review;

    @Column(name = "previous_finding_id", nullable = false)
    private Long previousFindingId;

    @Column(nullable = false, columnDefinition = "TEXT")
    private String reason;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @PrePersist
    void prePersist() {
        if (createdAt == null) {
            createdAt = Instant.now();
        }
    }
}
