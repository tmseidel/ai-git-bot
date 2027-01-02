package org.remus.giteabot.review.structured;

import jakarta.persistence.LockModeType;
import org.remus.giteabot.review.structured.entity.ReviewFinding;
import org.remus.giteabot.review.structured.entity.ReviewRecord;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.domain.Pageable;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface ReviewRecordRepository extends JpaRepository<ReviewRecord, Long> {

    Optional<ReviewRecord> findByOutputId(Long outputId);

    /** The review of an output, row-locked until the transaction ends: serializes its deliveries. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from ReviewRecord r where r.output.id = :outputId")
    Optional<ReviewRecord> findForUpdateByOutputId(@Param("outputId") Long outputId);

    /**
     * Finalized reviews of the same bot and pull request that were created before the output
     * {@code outputId}, newest first — the first one is the review a new review is matched against.
     */
    @Query("select r from ReviewRecord r join r.output o where o.gitIntegrationId = :integration "
            + "and o.botId = :bot and lower(o.repoOwner) = lower(:owner) and lower(o.repoName) = lower(:repo) "
            + "and o.prNumber = :pr and o.workflowKey = :key and o.id < :outputId "
            + "and r.state = org.remus.giteabot.review.structured.model.ReviewState.FINALIZED "
            + "order by o.id desc")
    List<ReviewRecord> findEarlierFinalized(@Param("integration") Long integration, @Param("bot") Long bot,
                                            @Param("owner") String owner, @Param("repo") String repo,
                                            @Param("pr") Long pr, @Param("key") String key,
                                            @Param("outputId") Long outputId, Pageable page);

    /**
     * The findings posted on the lines of their pull request that belong to one of the chains of
     * carried-over findings, newest first.
     *
     * @param origins ids of the first findings of the chains
     */
    @Query("""
            select f from ReviewFinding f join fetch f.review r join fetch r.output
            where f.postedInline = true and (f.originFindingId in :origins or f.id in :origins)
            order by f.id desc""")
    List<ReviewFinding> findPostedInline(@Param("origins") Collection<Long> origins);

    /**
     * The versions of one finding in the finalized reviews that report it, newest first.
     *
     * @param origin id of the first version
     */
    @Query("""
            select f from ReviewFinding f join fetch f.review r join fetch r.output
            where f.withdrawn = false and (f.originFindingId = :origin or f.id = :origin)
            and r.state = org.remus.giteabot.review.structured.model.ReviewState.FINALIZED
            order by f.id desc""")
    List<ReviewFinding> findVersions(@Param("origin") Long origin);
}
