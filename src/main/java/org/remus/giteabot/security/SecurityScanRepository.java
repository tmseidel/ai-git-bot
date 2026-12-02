package org.remus.giteabot.security;

import org.remus.giteabot.security.entity.SecurityScan;
import org.remus.giteabot.security.model.ScanRole;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface SecurityScanRepository extends JpaRepository<SecurityScan, Long> {

    Optional<SecurityScan> findByPrWorkflowRunIdAndRole(Long prWorkflowRunId, ScanRole role);

    List<SecurityScan> findByPrWorkflowRunId(Long prWorkflowRunId);

    /**
     * Scans of one repository commit in one role, newest first — lets a re-run reuse the scans an
     * earlier run already received for exactly these commits.
     */
    @Query("SELECT s FROM SecurityScan s"
            + " WHERE s.gitIntegrationId = :gitIntegrationId"
            + " AND LOWER(s.repoOwner) = LOWER(:repoOwner)"
            + " AND LOWER(s.repoName) = LOWER(:repoName)"
            + " AND s.role = :role"
            + " AND s.expectedCommitSha = :commitSha"
            + " ORDER BY s.id DESC")
    List<SecurityScan> findByCommit(@Param("gitIntegrationId") Long gitIntegrationId,
                                    @Param("repoOwner") String repoOwner,
                                    @Param("repoName") String repoName,
                                    @Param("role") ScanRole role,
                                    @Param("commitSha") String commitSha,
                                    Pageable pageable);

    @Modifying
    @Query("UPDATE SecurityScan s SET s.workflowOutputId = :outputId WHERE s.id IN :scanIds")
    int linkToOutput(@Param("scanIds") List<Long> scanIds, @Param("outputId") Long outputId);
}
