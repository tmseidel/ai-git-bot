package org.remus.giteabot.security;

import org.remus.giteabot.security.entity.SecurityScan;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

public interface SecurityScanRepository extends JpaRepository<SecurityScan, Long> {

    /** The scan uploaded for a workflow run (at most one). */
    Optional<SecurityScan> findByPrWorkflowRunId(Long prWorkflowRunId);

    @Modifying
    @Query("UPDATE SecurityScan s SET s.workflowOutputId = :outputId WHERE s.id = :scanId")
    int linkToOutput(@Param("scanId") Long scanId, @Param("outputId") Long outputId);
}
