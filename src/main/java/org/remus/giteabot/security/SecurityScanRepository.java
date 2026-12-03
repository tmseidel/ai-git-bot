package org.remus.giteabot.security;

import org.remus.giteabot.repository.model.PostReviewAction;
import org.remus.giteabot.security.entity.SecurityScan;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface SecurityScanRepository extends JpaRepository<SecurityScan, Long> {

    /** The scan uploaded for a workflow run (at most one). */
    Optional<SecurityScan> findByPrWorkflowRunId(Long prWorkflowRunId);

    /**
     * The formal review actions posted for the other scans of a pull request, newest first; the first
     * one tells whether a change request of the workflow is pending.
     */
    @Query("SELECT s.formalDecision FROM SecurityScan s WHERE s.gitIntegrationId = :integration "
            + "AND s.botId = :bot AND LOWER(s.repoOwner) = LOWER(:owner) AND LOWER(s.repoName) = LOWER(:repo) "
            + "AND s.prNumber = :pr AND s.formalDecision IS NOT NULL AND s.id <> :scanId "
            + "ORDER BY s.receivedAt DESC, s.id DESC")
    List<PostReviewAction> formalDecisionsOfPullRequest(@Param("integration") Long gitIntegrationId,
                                                        @Param("bot") Long botId, @Param("owner") String owner,
                                                        @Param("repo") String repo, @Param("pr") Long prNumber,
                                                        @Param("scanId") Long scanId);

    @Modifying
    @Query("UPDATE SecurityScan s SET s.formalDecision = :decision WHERE s.id = :scanId")
    int recordFormalDecision(@Param("scanId") Long scanId, @Param("decision") PostReviewAction decision);

    @Modifying
    @Query("UPDATE SecurityScan s SET s.workflowOutputId = :outputId WHERE s.id = :scanId")
    int linkToOutput(@Param("scanId") Long scanId, @Param("outputId") Long outputId);
}
