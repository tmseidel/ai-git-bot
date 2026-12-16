package org.remus.giteabot.reviewquality;

import jakarta.persistence.EntityManager;
import jakarta.persistence.Tuple;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.Join;
import jakarta.persistence.criteria.JoinType;
import jakarta.persistence.criteria.Path;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import lombok.RequiredArgsConstructor;
import org.remus.giteabot.admin.BotRepository;
import org.remus.giteabot.admin.entity.Bot;
import org.remus.giteabot.aiusage.entity.AiInteraction;
import org.remus.giteabot.aiusage.entity.AiInteraction_;
import org.remus.giteabot.learning.feedback.entity.WorkflowFeedback;
import org.remus.giteabot.learning.feedback.entity.WorkflowFeedback_;
import org.remus.giteabot.learning.feedback.model.FeedbackState;
import org.remus.giteabot.learning.knowledge.entity.KnowledgeLesson;
import org.remus.giteabot.learning.knowledge.entity.KnowledgeLessonRevision;
import org.remus.giteabot.learning.knowledge.entity.KnowledgeLessonRevision_;
import org.remus.giteabot.learning.knowledge.entity.KnowledgeLesson_;
import org.remus.giteabot.learning.knowledge.entity.LessonUsage;
import org.remus.giteabot.learning.knowledge.entity.LessonUsage_;
import org.remus.giteabot.learning.knowledge.LessonPathScope;
import org.remus.giteabot.review.structured.FindingCategories;
import org.remus.giteabot.review.structured.StructuredReviewService;
import org.remus.giteabot.review.structured.entity.ReviewAssessment;
import org.remus.giteabot.review.structured.entity.ReviewAssessment_;
import org.remus.giteabot.review.structured.entity.ReviewFinding;
import org.remus.giteabot.review.structured.entity.ReviewFindingLocation;
import org.remus.giteabot.review.structured.entity.ReviewFindingLocation_;
import org.remus.giteabot.review.structured.entity.ReviewFinding_;
import org.remus.giteabot.review.structured.entity.ReviewRecord;
import org.remus.giteabot.review.structured.entity.ReviewRecord_;
import org.remus.giteabot.review.structured.entity.WorkflowOutput;
import org.remus.giteabot.review.structured.entity.WorkflowOutput_;
import org.remus.giteabot.review.structured.model.ReviewState;
import org.remus.giteabot.reviewquality.entity.PrOutcome;
import org.remus.giteabot.reviewquality.entity.PrOutcome_;
import org.remus.giteabot.workflowrun.entity.WorkflowRun;
import org.remus.giteabot.workflowrun.entity.WorkflowRun_;
import org.remus.giteabot.reviewquality.model.ReviewQualityFacts.DataSince;
import org.remus.giteabot.reviewquality.model.ReviewQualityFacts.Dataset;
import org.remus.giteabot.reviewquality.model.ReviewQualityFacts.FeedbackFact;
import org.remus.giteabot.reviewquality.model.ReviewQualityFacts.FindingFact;
import org.remus.giteabot.reviewquality.model.ReviewQualityFacts.OutcomeFact;
import org.remus.giteabot.reviewquality.model.ReviewQualityFacts.PrKey;
import org.remus.giteabot.reviewquality.model.ReviewQualityFacts.ReviewFact;
import org.remus.giteabot.reviewquality.model.ReviewQualityFacts.RunUsage;
import org.remus.giteabot.util.RepositoryScope;
import org.remus.giteabot.util.TextSupport;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Reads the facts of the Review quality page. Every read is one query over the selected scope and
 * period — rows first, then grouped counts — so a page takes a fixed number of queries however many
 * reviews, findings and feedback records there are.
 */
@Service
@RequiredArgsConstructor
public class ReviewQualityLoader {

    static final String WORKFLOW_KEY = StructuredReviewService.WORKFLOW_KEY;

    private final EntityManager entityManager;
    private final BotRepository botRepository;

    /** An active lesson revision, for the Accuracy tab. */
    public record ActiveLesson(long lessonId, String reference, Long botId, String owner, String repo,
                               long revisionId, int revision, String category, List<String> paths,
                               Instant activatedAt, boolean reviewRequired, long usage) {

        public ActiveLesson {
            owner = TextSupport.lowerOrNull(owner);
            repo = TextSupport.lowerOrNull(repo);
        }
    }

    /** Reviews created since {@code since} with their findings, feedback, outcomes and AI usage. */
    @Transactional(readOnly = true)
    public Dataset load(RepositoryScope scope, Instant since) {
        return new Dataset(reviews(scope, since), firstFinalized(scope, since), findings(scope, since),
                feedback(scope, since), outcomes(scope, since), runs(scope, since), botNames(), dataSince());
    }

    /** Lesson revisions active now, with the number of reviews each was supplied to. */
    @Transactional(readOnly = true)
    public List<ActiveLesson> activeLessons(RepositoryScope scope) {
        CriteriaBuilder cb = entityManager.getCriteriaBuilder();
        CriteriaQuery<Tuple> query = cb.createTupleQuery();
        Root<KnowledgeLesson> lesson = query.from(KnowledgeLesson.class);
        Root<KnowledgeLessonRevision> revision = query.from(KnowledgeLessonRevision.class);
        List<Predicate> predicates = new ArrayList<>();
        predicates.add(cb.equal(revision.get(KnowledgeLessonRevision_.lessonId),
                lesson.get(KnowledgeLesson_.id)));
        predicates.add(cb.equal(lesson.get(KnowledgeLesson_.activeRevision),
                revision.get(KnowledgeLessonRevision_.revisionNumber)));
        predicates.add(cb.isNotNull(revision.get(KnowledgeLessonRevision_.activatedAt)));
        predicates.add(cb.equal(lesson.get(KnowledgeLesson_.workflowKey), WORKFLOW_KEY));
        predicates.addAll(scope.predicates(cb, lesson.get(KnowledgeLesson_.botId),
                lesson.get(KnowledgeLesson_.repoOwner), lesson.get(KnowledgeLesson_.repoName)));
        Path<Long> lessonId = lesson.get(KnowledgeLesson_.id);
        Path<String> reference = lesson.get(KnowledgeLesson_.reference);
        Path<Long> botId = lesson.get(KnowledgeLesson_.botId);
        Path<String> repoOwner = lesson.get(KnowledgeLesson_.repoOwner);
        Path<String> repoName = lesson.get(KnowledgeLesson_.repoName);
        Path<Long> revisionId = revision.get(KnowledgeLessonRevision_.id);
        Path<Integer> revisionNumber = revision.get(KnowledgeLessonRevision_.revisionNumber);
        Path<String> category = revision.get(KnowledgeLessonRevision_.category);
        Path<String> pathScopes = revision.get(KnowledgeLessonRevision_.pathScopes);
        Path<Instant> activatedAt = revision.get(KnowledgeLessonRevision_.activatedAt);
        Path<Boolean> reviewRequired = lesson.get(KnowledgeLesson_.reviewRequired);
        query.select(cb.tuple(lessonId, reference, botId, repoOwner, repoName, revisionId, revisionNumber,
                        category, pathScopes, activatedAt, reviewRequired))
                .where(predicates)
                .orderBy(cb.desc(activatedAt), cb.desc(lessonId));
        List<Tuple> rows = entityManager.createQuery(query).getResultList();
        Map<Long, Long> usage = usage(scope);
        List<ActiveLesson> lessons = new ArrayList<>();
        for (Tuple row : rows) {
            String rawCategory = row.get(category);
            lessons.add(new ActiveLesson(row.get(lessonId), row.get(reference), row.get(botId),
                    row.get(repoOwner), row.get(repoName), row.get(revisionId),
                    row.get(revisionNumber), rawCategory == null ? null : FindingCategories.normalize(rawCategory),
                    LessonPathScope.deserialize(row.get(pathScopes)), row.get(activatedAt), row.get(reviewRequired),
                    usage.getOrDefault(row.get(revisionId), 0L)));
        }
        return lessons;
    }

    private Map<Long, Long> usage(RepositoryScope scope) {
        CriteriaBuilder cb = entityManager.getCriteriaBuilder();
        CriteriaQuery<Tuple> query = cb.createTupleQuery();
        Root<LessonUsage> usage = query.from(LessonUsage.class);
        Root<KnowledgeLesson> lesson = query.from(KnowledgeLesson.class);
        List<Predicate> predicates = new ArrayList<>();
        predicates.add(cb.equal(lesson.get(KnowledgeLesson_.id), usage.get(LessonUsage_.lessonId)));
        predicates.add(cb.equal(lesson.get(KnowledgeLesson_.workflowKey), WORKFLOW_KEY));
        predicates.addAll(scope.predicates(cb, lesson.get(KnowledgeLesson_.botId),
                lesson.get(KnowledgeLesson_.repoOwner), lesson.get(KnowledgeLesson_.repoName)));
        Path<Long> revisionId = usage.get(LessonUsage_.revisionId);
        Expression<Long> count = cb.count(usage);
        query.select(cb.tuple(revisionId, count)).where(predicates).groupBy(revisionId);
        Map<Long, Long> totals = new HashMap<>();
        for (Tuple row : entityManager.createQuery(query).getResultList()) {
            totals.put(row.get(revisionId), row.get(count));
        }
        return totals;
    }

    // ------------------------------------------------------------------ reads

    private List<ReviewFact> reviews(RepositoryScope scope, Instant since) {
        CriteriaBuilder cb = entityManager.getCriteriaBuilder();
        CriteriaQuery<ReviewFact> query = cb.createQuery(ReviewFact.class);
        Root<ReviewRecord> review = query.from(ReviewRecord.class);
        Join<ReviewRecord, WorkflowOutput> output = review.join(ReviewRecord_.output);
        Join<ReviewRecord, ReviewAssessment> assessment = review.join(ReviewRecord_.assessment, JoinType.LEFT);
        query.select(cb.construct(ReviewFact.class,
                        review.get(ReviewRecord_.id),
                        output.get(WorkflowOutput_.id),
                        output.get(WorkflowOutput_.reference),
                        output.get(WorkflowOutput_.botId),
                        output.get(WorkflowOutput_.gitIntegrationId),
                        output.get(WorkflowOutput_.repoOwner),
                        output.get(WorkflowOutput_.repoName),
                        output.get(WorkflowOutput_.prNumber),
                        output.get(WorkflowOutput_.prAuthor),
                        output.get(WorkflowOutput_.prTitle),
                        output.get(WorkflowOutput_.workflowRunId),
                        review.get(ReviewRecord_.state),
                        output.get(WorkflowOutput_.createdAt),
                        assessment.get(ReviewAssessment_.conclusion),
                        review.get(ReviewRecord_.diffFiles),
                        review.get(ReviewRecord_.diffAdditions),
                        review.get(ReviewRecord_.diffDeletions),
                        review.get(ReviewRecord_.fingerprinted)))
                .where(outputs(cb, output, scope, since))
                .orderBy(cb.asc(output.get(WorkflowOutput_.createdAt)), cb.asc(output.get(WorkflowOutput_.id)));
        return entityManager.createQuery(query).getResultList();
    }

    /** First finalized review of every pull request with a finalized review since {@code since}. */
    private Map<PrKey, Instant> firstFinalized(RepositoryScope scope, Instant since) {
        CriteriaBuilder cb = entityManager.getCriteriaBuilder();
        CriteriaQuery<Tuple> query = cb.createTupleQuery();
        Root<ReviewRecord> review = query.from(ReviewRecord.class);
        Join<ReviewRecord, WorkflowOutput> output = review.join(ReviewRecord_.output);
        List<Predicate> predicates = new ArrayList<>();
        predicates.add(cb.equal(output.get(WorkflowOutput_.workflowKey), WORKFLOW_KEY));
        predicates.add(cb.equal(review.get(ReviewRecord_.state), ReviewState.FINALIZED));
        predicates.addAll(scope.predicates(cb, output.get(WorkflowOutput_.botId),
                output.get(WorkflowOutput_.repoOwner), output.get(WorkflowOutput_.repoName)));
        Path<Long> integrationId = output.get(WorkflowOutput_.gitIntegrationId);
        Path<Long> botId = output.get(WorkflowOutput_.botId);
        Expression<String> repoOwner = cb.lower(output.get(WorkflowOutput_.repoOwner));
        Expression<String> repoName = cb.lower(output.get(WorkflowOutput_.repoName));
        Path<Long> prNumber = output.get(WorkflowOutput_.prNumber);
        Path<Instant> createdAt = output.get(WorkflowOutput_.createdAt);
        Expression<Instant> first = cb.least(createdAt);
        query.select(cb.tuple(integrationId, botId, repoOwner, repoName, prNumber, first))
                .where(predicates)
                .groupBy(integrationId, botId, repoOwner, repoName, prNumber)
                .having(cb.greaterThanOrEqualTo(cb.greatest(createdAt), since));
        Map<PrKey, Instant> firsts = new HashMap<>();
        for (Tuple row : entityManager.createQuery(query).getResultList()) {
            if (row.get(botId) == null || row.get(prNumber) == null) {
                continue;
            }
            firsts.put(new PrKey(row.get(integrationId), row.get(botId), row.get(repoOwner), row.get(repoName),
                    row.get(prNumber)), row.get(first));
        }
        return firsts;
    }

    private List<FindingFact> findings(RepositoryScope scope, Instant since) {
        CriteriaBuilder cb = entityManager.getCriteriaBuilder();
        CriteriaQuery<FindingFact> query = cb.createQuery(FindingFact.class);
        Root<ReviewFinding> finding = query.from(ReviewFinding.class);
        Join<ReviewFinding, ReviewRecord> review = finding.join(ReviewFinding_.review);
        Join<ReviewRecord, WorkflowOutput> output = review.join(ReviewRecord_.output);
        Join<ReviewFinding, ReviewFindingLocation> location = finding.join(ReviewFinding_.locations, JoinType.LEFT);
        location.on(cb.equal(location.get(ReviewFindingLocation_.position), 0));
        List<Predicate> predicates = outputs(cb, output, scope, since);
        predicates.add(cb.isFalse(finding.get(ReviewFinding_.withdrawn)));
        predicates.add(cb.equal(review.get(ReviewRecord_.state), ReviewState.FINALIZED));
        query.select(cb.construct(FindingFact.class,
                        finding.get(ReviewFinding_.id),
                        review.get(ReviewRecord_.id),
                        finding.get(ReviewFinding_.severity),
                        finding.get(ReviewFinding_.category),
                        finding.get(ReviewFinding_.originFindingId),
                        location.get(ReviewFindingLocation_.path)))
                .where(predicates);
        return entityManager.createQuery(query).getResultList();
    }

    private List<FeedbackFact> feedback(RepositoryScope scope, Instant since) {
        CriteriaBuilder cb = entityManager.getCriteriaBuilder();
        CriteriaQuery<FeedbackFact> query = cb.createQuery(FeedbackFact.class);
        Root<WorkflowFeedback> feedback = query.from(WorkflowFeedback.class);
        Root<WorkflowOutput> output = query.from(WorkflowOutput.class);
        List<Predicate> predicates = outputs(cb, output, scope, since);
        predicates.add(cb.equal(output.get(WorkflowOutput_.id), feedback.get(WorkflowFeedback_.outputId)));
        predicates.add(cb.equal(feedback.get(WorkflowFeedback_.state), FeedbackState.EFFECTIVE));
        query.select(cb.construct(FeedbackFact.class, feedback.get(WorkflowFeedback_.outputId),
                        feedback.get(WorkflowFeedback_.findingId), feedback.get(WorkflowFeedback_.verdict),
                        feedback.get(WorkflowFeedback_.createdAt)))
                .where(predicates);
        return entityManager.createQuery(query).getResultList();
    }

    private Map<PrKey, OutcomeFact> outcomes(RepositoryScope scope, Instant since) {
        CriteriaBuilder cb = entityManager.getCriteriaBuilder();
        CriteriaQuery<PrOutcome> query = cb.createQuery(PrOutcome.class);
        Root<PrOutcome> outcome = query.from(PrOutcome.class);
        List<Predicate> predicates = new ArrayList<>();
        predicates.add(cb.greaterThanOrEqualTo(outcome.get(PrOutcome_.closedAt), since));
        // Outcomes are stored lower-cased.
        predicates.addAll(scope.lowerCasedPredicates(cb, outcome.get(PrOutcome_.botId),
                outcome.get(PrOutcome_.repoOwner), outcome.get(PrOutcome_.repoName)));
        query.select(outcome).where(predicates);
        Map<PrKey, OutcomeFact> outcomes = new HashMap<>();
        for (PrOutcome record : entityManager.createQuery(query).getResultList()) {
            outcomes.put(new PrKey(record.getGitIntegrationId(), record.getBotId(), record.getRepoOwner(),
                    record.getRepoName(), record.getPrNumber()), new OutcomeFact(record.getState(),
                    record.getClosedAt()));
        }
        return outcomes;
    }

    private List<RunUsage> runs(RepositoryScope scope, Instant since) {
        CriteriaBuilder cb = entityManager.getCriteriaBuilder();
        CriteriaQuery<RunUsage> query = cb.createQuery(RunUsage.class);
        Root<AiInteraction> interaction = query.from(AiInteraction.class);
        Join<AiInteraction, WorkflowRun> run = interaction.join(AiInteraction_.workflowRun);
        List<Predicate> predicates = new ArrayList<>();
        predicates.add(cb.equal(run.get(WorkflowRun_.workflowType), WORKFLOW_KEY));
        predicates.add(cb.greaterThanOrEqualTo(run.get(WorkflowRun_.startedAt), since));
        predicates.addAll(scope.predicates(cb, run.get(WorkflowRun_.botId), run.get(WorkflowRun_.repoOwner),
                run.get(WorkflowRun_.repoName)));
        Path<Long> runId = run.get(WorkflowRun_.id);
        Path<Long> botId = run.get(WorkflowRun_.botId);
        Path<String> repoOwner = run.get(WorkflowRun_.repoOwner);
        Path<String> repoName = run.get(WorkflowRun_.repoName);
        Path<Long> number = run.get(WorkflowRun_.triggerNumber);
        Path<Instant> startedAt = run.get(WorkflowRun_.startedAt);
        // The cost is the one stored when each interaction ended; today's prices play no part.
        Path<BigDecimal> cost = interaction.get(AiInteraction_.cost);
        Expression<Long> tokens = cb.sum(interaction.get(AiInteraction_.inputTokens),
                interaction.get(AiInteraction_.outputTokens));
        query.select(cb.construct(RunUsage.class, runId, botId, repoOwner, repoName, number, startedAt,
                        cb.coalesce(cb.sum(cost), BigDecimal.ZERO),
                        cb.coalesce(cb.sum(cb.<Long>selectCase().when(cb.isNotNull(cost), tokens).otherwise(0L)), 0L),
                        cb.coalesce(cb.sum(cb.<Long>selectCase().when(cb.isNull(cost), tokens).otherwise(0L)), 0L)))
                .where(predicates)
                .groupBy(runId, botId, repoOwner, repoName, number, startedAt);
        return entityManager.createQuery(query).getResultList();
    }

    private DataSince dataSince() {
        Object[] row = entityManager.createQuery("SELECT "
                        + "MIN(CASE WHEN r.fingerprinted = true THEN o.createdAt ELSE NULL END), "
                        + "MIN(CASE WHEN o.prAuthor IS NOT NULL THEN o.createdAt ELSE NULL END), "
                        + "MIN(CASE WHEN r.diffFiles IS NOT NULL THEN o.createdAt ELSE NULL END), "
                        + "MIN(CASE WHEN o.workflowRunId IS NOT NULL THEN o.createdAt ELSE NULL END) "
                        + "FROM ReviewRecord r JOIN r.output o WHERE o.workflowKey = :key", Object[].class)
                .setParameter("key", WORKFLOW_KEY).getSingleResult();
        Instant outcomes = entityManager.createQuery("SELECT MIN(p.updatedAt) FROM PrOutcome p", Instant.class)
                .getSingleResult();
        return new DataSince((Instant) row[0], (Instant) row[1], (Instant) row[2], (Instant) row[3], outcomes);
    }

    private Map<Long, String> botNames() {
        List<Long> ids = entityManager.createQuery("SELECT DISTINCT o.botId FROM WorkflowOutput o "
                + "WHERE o.workflowKey = :key", Long.class).setParameter("key", WORKFLOW_KEY).getResultList();
        return names(ids);
    }

    /** Bots that have agentic-review records, for the filter. */
    @Transactional(readOnly = true)
    public Map<Long, String> botOptions() {
        return botNames();
    }

    /** {@code owner/repo} of every repository with agentic-review records, for the filter. */
    @Transactional(readOnly = true)
    public List<String> projectOptions() {
        return entityManager.createQuery("SELECT DISTINCT o.repoOwner, o.repoName FROM WorkflowOutput o "
                        + "WHERE o.workflowKey = :key", Object[].class)
                .setParameter("key", WORKFLOW_KEY).getResultList().stream()
                .map(row -> row[0] + "/" + row[1]).distinct().sorted(String.CASE_INSENSITIVE_ORDER).toList();
    }

    private Map<Long, String> names(Collection<Long> botIds) {
        Set<Long> ids = botIds.stream().filter(Objects::nonNull).collect(Collectors.toSet());
        if (ids.isEmpty()) {
            return Map.of();
        }
        Map<Long, String> names = new LinkedHashMap<>();
        for (Bot bot : botRepository.findAllById(ids)) {
            names.put(bot.getId(), bot.getName());
        }
        return names;
    }

    private static List<Predicate> outputs(CriteriaBuilder cb, Path<WorkflowOutput> output,
                                           RepositoryScope scope, Instant since) {
        List<Predicate> predicates = new ArrayList<>();
        predicates.add(cb.equal(output.get(WorkflowOutput_.workflowKey), WORKFLOW_KEY));
        predicates.add(cb.greaterThanOrEqualTo(output.get(WorkflowOutput_.createdAt), since));
        predicates.addAll(scope.predicates(cb, output.get(WorkflowOutput_.botId),
                output.get(WorkflowOutput_.repoOwner), output.get(WorkflowOutput_.repoName)));
        return predicates;
    }
}
