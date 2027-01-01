package org.remus.giteabot.review.structured.entity;

import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Embedded;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OneToMany;
import jakarta.persistence.OrderBy;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.NoArgsConstructor;
import lombok.ToString;
import org.remus.giteabot.review.structured.FindingMatcher;
import org.remus.giteabot.review.structured.ReviewReferences;
import org.remus.giteabot.review.structured.model.ReviewSeverity;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * One finding of a structured review.
 *
 * <p>{@code ordinal} is assigned by the application on first submission and is the
 * public {@code O1234-F<ordinal>} identity, unless the finding carries over an earlier one and
 * keeps its reference ({@link #getReference()}). Rendering order, severity changes and later
 * corrections never renumber it, so feedback stays attached to the same finding.
 * {@code clientKey} is the draft-local key the model uses for idempotent upserts.</p>
 */
@Data
@NoArgsConstructor
@Entity
@Table(name = "review_findings",
        uniqueConstraints = {
                @UniqueConstraint(name = "uk_review_findings_review_ordinal",
                        columnNames = {"review_id", "ordinal"}),
                @UniqueConstraint(name = "uk_review_findings_review_client_key",
                        columnNames = {"review_id", "client_key"})
        })
public class ReviewFinding {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "review_id", nullable = false)
    @ToString.Exclude
    @EqualsAndHashCode.Exclude
    private ReviewRecord review;

    @Column(nullable = false)
    private int ordinal;

    @Column(name = "client_key", nullable = false, length = 128)
    private String clientKey;

    @Column(nullable = false)
    private int revision;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private ReviewSeverity severity;

    @Column(nullable = false, length = 64)
    private String category;

    @Column(nullable = false, length = 512)
    private String title;

    @Column(nullable = false, columnDefinition = "TEXT")
    private String explanation;

    @Column(nullable = false, columnDefinition = "TEXT")
    private String impact;

    @Column(nullable = false, columnDefinition = "TEXT")
    private String recommendation;

    /** An exact replacement for lines of the pull request head; {@code null} when there is none. */
    @Embedded
    private ReviewFindingSuggestion suggestion;

    @Column(nullable = false)
    private boolean withdrawn;

    @Column(name = "withdrawal_reason", length = 1024)
    private String withdrawalReason;

    /**
     * The previous review's finding this one carries over, as the agent declared it in a follow-up
     * review; part of the review's content. {@code null} for a new finding.
     */
    @Column(name = "continues_finding_id")
    private Long continuesFindingId;

    /** Hash of the normalised first path, category and title words ({@link FindingMatcher}). */
    @Column(name = "fingerprint", length = 64)
    private String fingerprint;

    /** The finding of the pull request's previous review this one continues; {@code null} if new. */
    @Column(name = "previous_finding_id")
    private Long previousFindingId;

    /** The first finding of the chain this one continues (itself when it is new). */
    @Column(name = "origin_finding_id")
    private Long originFindingId;

    /** The reference of the first finding of the chain, when this one carries an earlier finding over. */
    @Column(name = "first_reference", length = 64)
    private String firstReference;

    /** Whether this review posted the finding on the pull request's lines; delivery metadata. */
    @Column(name = "posted_inline", nullable = false)
    private boolean postedInline;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @OneToMany(mappedBy = "finding", cascade = CascadeType.ALL, orphanRemoval = true)
    @OrderBy("position ASC")
    @ToString.Exclude
    @EqualsAndHashCode.Exclude
    private List<ReviewFindingLocation> locations = new ArrayList<>();

    @PrePersist
    void prePersist() {
        Instant now = Instant.now();
        if (createdAt == null) {
            createdAt = now;
        }
        if (updatedAt == null) {
            updatedAt = now;
        }
    }

    @PreUpdate
    void preUpdate() {
        updatedAt = Instant.now();
    }

    /**
     * The public reference: the one the finding was first published with, however many re-reviews
     * carried it over since.
     */
    public String getReference() {
        return firstReference != null ? firstReference
                : ReviewReferences.finding(review.getOutput().getReference(), ordinal);
    }

    /** Makes this finding a later version of {@code earlier}, which gives it its identity. */
    public void continueFrom(ReviewFinding earlier) {
        originFindingId = earlier.originId();
        firstReference = earlier.getReference();
    }

    /** Identifies the finding across the reviews that carry it over: the id of its first version. */
    public Long originId() {
        return originFindingId != null ? originFindingId : id;
    }
}
