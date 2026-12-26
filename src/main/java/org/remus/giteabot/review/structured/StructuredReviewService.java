package org.remus.giteabot.review.structured;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.remus.giteabot.review.structured.entity.ReviewAssessment;
import org.remus.giteabot.review.structured.entity.ReviewFinding;
import org.remus.giteabot.review.structured.entity.ReviewFindingLocation;
import org.remus.giteabot.review.structured.entity.ReviewFindingResolution;
import org.remus.giteabot.review.structured.entity.ReviewFindingSuggestion;
import org.remus.giteabot.review.structured.entity.ReviewRecord;
import org.remus.giteabot.review.structured.entity.WorkflowOutput;
import org.remus.giteabot.review.structured.model.AssessmentDraft;
import org.remus.giteabot.review.structured.model.CodeSuggestion;
import org.remus.giteabot.review.structured.model.DraftSnapshot;
import org.remus.giteabot.review.structured.model.FinalizedReview;
import org.remus.giteabot.review.structured.model.FindingDraft;
import org.remus.giteabot.review.structured.model.FindingHandle;
import org.remus.giteabot.review.structured.model.FollowUpProgress;
import org.remus.giteabot.review.structured.model.FollowUpScope;
import org.remus.giteabot.review.structured.model.InlineContent;
import org.remus.giteabot.review.structured.model.LocationDraft;
import org.remus.giteabot.review.structured.model.PostedInline;
import org.remus.giteabot.review.structured.model.PreviousReview;
import org.remus.giteabot.review.structured.model.ReferenceNamespace;
import org.remus.giteabot.review.structured.model.ReviewConclusion;
import org.remus.giteabot.review.structured.model.ReviewDraftHandle;
import org.remus.giteabot.review.structured.model.ReviewDraftRequest;
import org.remus.giteabot.review.structured.model.ReviewScope;
import org.remus.giteabot.review.structured.model.ReviewSeverity;
import org.remus.giteabot.review.structured.model.ReviewState;
import org.remus.giteabot.util.Digests;
import org.remus.giteabot.util.TextSupport;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import org.springframework.data.domain.PageRequest;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Owns the agentic-review draft: creation, finding/assessment submission, and the single
 * finalizing transition that freezes the record.
 *
 * <p>Every mutation takes the caller's expected {@code draftRevision}; a mismatch, a
 * non-draft record or a mismatched finding count is reported as
 * {@link ReviewDraftConflictException} carrying the current revision, so a tool layer can
 * tell the model to re-read the draft instead of guessing. Content is validated here, not
 * in the caller: severity counts, ordinals, references and the content hash are always
 * derived from persisted rows.</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class StructuredReviewService {

    public static final String WORKFLOW_KEY = "agentic-review";
    public static final String STAGE_REVIEW = "review";
    public static final int SCHEMA_VERSION = 1;

    static final int MAX_FINDINGS = 50;
    static final int MAX_LOCATIONS_PER_FINDING = 20;
    static final int MAX_CLIENT_KEY_CHARS = 128;
    static final int MAX_CATEGORY_CHARS = 64;
    static final int MAX_TITLE_CHARS = 512;
    static final int MAX_EXPLANATION_CHARS = 20_000;
    static final int MAX_IMPACT_CHARS = 4_000;
    static final int MAX_RECOMMENDATION_CHARS = 4_000;
    static final int MAX_SUMMARY_CHARS = 4_000;
    static final int MAX_REVIEWED_AREAS_CHARS = 4_000;
    static final int MAX_LIMITATIONS_CHARS = 4_000;
    static final int MAX_LOCATION_DESCRIPTION_CHARS = 4_000;
    static final int MAX_PATH_CHARS = 1024;
    static final int MAX_WITHDRAWAL_REASON_CHARS = 1024;
    static final int MAX_RESOLUTION_REASON_CHARS = 2_000;

    private static final Pattern FINDING_REFERENCE = Pattern.compile("(O[1-9][0-9]*)-F([1-9][0-9]*)");

    private final WorkflowOutputRepository outputRepository;
    private final ReviewRecordRepository reviewRepository;
    private final ReferenceAllocator referenceAllocator;

    /**
     * Creates the {@code O<n>} output identity and its empty draft in one transaction. The
     * reference is allocated before the row is written, so a caller never holds a reference
     * that was not reserved.
     */
    @Transactional
    public ReviewDraftHandle createDraft(ReviewDraftRequest request) {
        WorkflowOutput output = new WorkflowOutput();
        output.setReference(referenceAllocator.next(ReferenceNamespace.OUTPUT));
        output.setGitIntegrationId(requireValue(request.gitIntegrationId(), "gitIntegrationId"));
        output.setBotId(requireValue(request.botId(), "botId"));
        output.setRepoOwner(requireText(request.repoOwner(), 255, "repoOwner"));
        output.setRepoName(requireText(request.repoName(), 255, "repoName"));
        output.setProviderRepositoryId(optionalText(request.providerRepositoryId(), 255,
                "providerRepositoryId"));
        output.setPrNumber(requireValue(request.prNumber(), "prNumber"));
        output.setWorkflowKey(WORKFLOW_KEY);
        output.setStage(STAGE_REVIEW);
        output.setPrWorkflowRunId(request.prWorkflowRunId());
        output.setInvocationId(requireText(request.invocationId(), 36, "invocationId"));
        output.setPrAuthor(clip(request.prAuthor(), 255));
        output.setPrTitle(clip(request.prTitle(), 512));
        outputRepository.save(output);

        ReviewRecord record = new ReviewRecord();
        record.setOutput(output);
        record.setState(ReviewState.DRAFT);
        record.setSchemaVersion(SCHEMA_VERSION);
        record.setBaseSha(optionalText(request.baseSha(), 64, "baseSha"));
        record.setHeadSha(optionalText(request.headSha(), 64, "headSha"));
        record.setDiffFiles(nonNegative(request.diffFiles()));
        record.setDiffAdditions(nonNegative(request.diffAdditions()));
        record.setDiffDeletions(nonNegative(request.diffDeletions()));
        record.setDraftRevision(0);
        reviewRepository.save(record);

        log.debug("Created review draft {} ({}) for {} {}/{}#{}", record.getId(),
                output.getReference(), output.getWorkflowKey(), output.getRepoOwner(),
                output.getRepoName(), output.getPrNumber());
        return new ReviewDraftHandle(record.getId(), output.getReference(), record.getDraftRevision());
    }

    /**
     * Creates or updates the finding identified by {@code draft.clientKey()}. A correction
     * keeps the finding's ordinal and reference and advances its revision; any change
     * invalidates the current assessment.
     *
     * <p>No draft revision is required here: the finding's own {@code expectedFindingRevision}
     * is the conflict guard, so several findings can be submitted in one batch without each
     * submission invalidating the next.</p>
     */
    @Transactional
    public FindingHandle upsertFinding(long reviewId, Integer expectedFindingRevision,
                                       FindingDraft draft) {
        return upsertFinding(reviewId, expectedFindingRevision, draft, null, null);
    }

    /**
     * {@link #upsertFinding(long, Integer, FindingDraft)} for a follow-up review.
     *
     * @param continues the previous review's finding this one carries over ({@code O41-F2}), or
     *                  {@code null}; a correction that omits it keeps the finding's link
     * @param scope     the code changed since the previous review, or {@code null} when new findings
     *                  are not restricted; a new finding (one that carries nothing over) below
     *                  {@link ReviewSeverity#BLOCKER} must point into it
     */
    @Transactional
    public FindingHandle upsertFinding(long reviewId, Integer expectedFindingRevision,
                                       FindingDraft draft, String continues, FollowUpScope scope) {
        ReviewRecord review = requireMutableDraft(reviewId);
        if (draft == null) {
            throw new InvalidReviewContentException("finding", "A finding submission is required");
        }
        String clientKey = requireText(draft.clientKey(), MAX_CLIENT_KEY_CHARS, "clientKey");
        List<LocationDraft> locationDrafts = draft.locations() == null ? List.of() : draft.locations();
        if (locationDrafts.size() > MAX_LOCATIONS_PER_FINDING) {
            throw new InvalidReviewContentException("locations",
                    "At most " + MAX_LOCATIONS_PER_FINDING + " locations are allowed per finding");
        }
        validateLocations(locationDrafts);
        ReviewSeverity severity = requireSeverity(draft.severity());

        ReviewFinding finding = findActiveByClientKey(review, clientKey);
        if (finding != null && expectedFindingRevision != null
                && expectedFindingRevision != finding.getRevision()) {
            throw new ReviewDraftConflictException("Finding '" + clientKey + "' is at revision "
                    + finding.getRevision() + ", not " + expectedFindingRevision,
                    review.getDraftRevision());
        }
        Long continuesId = continuesId(review, finding, continues);
        if (continuesId == null && scope != null && review.getFollowUpOfReviewId() != null
                && severity != ReviewSeverity.BLOCKER && !inScope(scope, locationDrafts)) {
            throw new InvalidReviewContentException("evidence", "This is a follow-up review: a new "
                    + severity + " finding must point (side HEAD, with lines) into code changed since the "
                    + "previous review (" + scope.fromSha() + "). Problems elsewhere are reported only when "
                    + "they are BLOCKER. If this continues a finding of the previous review, send its "
                    + "reference as `continues`.");
        }
        if (finding == null) {
            if (findByClientKey(review, clientKey) != null) {
                throw new ReviewDraftConflictException("Finding '" + clientKey
                        + "' was withdrawn; submit a new clientKey", review.getDraftRevision());
            }
            if (review.getFindings().size() >= MAX_FINDINGS) {
                throw new InvalidReviewContentException("findings",
                        "At most " + MAX_FINDINGS + " findings are allowed per review");
            }
            finding = new ReviewFinding();
            finding.setReview(review);
            finding.setClientKey(clientKey);
            finding.setOrdinal(nextOrdinal(review));
            review.getFindings().add(finding);
        }

        finding.setSeverity(severity);
        finding.setCategory(requireText(draft.category(), MAX_CATEGORY_CHARS, "category"));
        finding.setTitle(requireText(draft.title(), MAX_TITLE_CHARS, "title"));
        finding.setExplanation(requireText(draft.explanation(), MAX_EXPLANATION_CHARS, "explanation"));
        finding.setImpact(requireText(draft.impact(), MAX_IMPACT_CHARS, "impact"));
        finding.setRecommendation(
                requireText(draft.recommendation(), MAX_RECOMMENDATION_CHARS, "recommendation"));
        finding.setSuggestion(ReviewFindingSuggestion.of(draft.suggestion()));
        finding.setContinuesFindingId(continuesId);
        finding.setRevision(finding.getRevision() + 1);
        replaceLocations(finding, locationDrafts);
        if (continuesId != null) {
            // Carrying a previous finding over replaces an earlier decision that it was resolved.
            review.getResolutions().removeIf(resolution -> continuesId.equals(resolution.getPreviousFindingId()));
        }

        invalidateAssessment(review);
        review.bumpDraftRevision();
        return new FindingHandle(finding.getOrdinal(),
                ReviewReferences.finding(review.getOutput().getReference(), finding.getOrdinal()),
                finding.getRevision());
    }

    /**
     * The previous finding {@code finding} carries over after this submission: the one
     * {@code continues} names (which no other active finding of the draft may carry over), or the
     * link the finding already has when {@code continues} is omitted.
     */
    private Long continuesId(ReviewRecord review, ReviewFinding finding, String continues) {
        if (continues == null || continues.isBlank()) {
            return finding == null ? null : finding.getContinuesFindingId();
        }
        ReviewFinding previous = previousFinding(review, continues, "continues");
        Long id = previous.getId();
        activeFindings(review).stream()
                .filter(other -> other != finding && id.equals(other.getContinuesFindingId()))
                .findFirst()
                .ifPresent(other -> {
                    throw new InvalidReviewContentException("continues", continues.strip()
                            + " is already carried over by finding "
                            + ReviewReferences.finding(review.getOutput().getReference(), other.getOrdinal())
                            + " of this review; correct that finding instead");
                });
        return id;
    }

    private static boolean inScope(FollowUpScope scope, List<LocationDraft> locations) {
        return locations.stream().anyMatch(location -> scope.covers(location.path(), location.side(),
                location.startLine(), location.endLine()));
    }

    /**
     * Declares a finding of the previous review resolved at the reviewed head (follow-up reviews
     * only). Declaring it again replaces the reason; a finding the draft carries over cannot be
     * resolved until that finding is withdrawn.
     */
    @Transactional
    public ReviewDraftHandle resolveFinding(long reviewId, String reference, String reason) {
        ReviewRecord review = requireMutableDraft(reviewId);
        ReviewFinding previous = previousFinding(review, reference, "reference");
        String text = requireText(reason, MAX_RESOLUTION_REASON_CHARS, "reason");
        activeFindings(review).stream()
                .filter(finding -> previous.getId().equals(finding.getContinuesFindingId()))
                .findFirst()
                .ifPresent(finding -> {
                    throw new InvalidReviewContentException("reference", reference.strip()
                            + " is carried over by finding "
                            + ReviewReferences.finding(review.getOutput().getReference(), finding.getOrdinal())
                            + " of this review; withdraw that finding first if the problem is fixed");
                });
        ReviewFindingResolution resolution = review.getResolutions().stream()
                .filter(existing -> previous.getId().equals(existing.getPreviousFindingId()))
                .findFirst()
                .orElseGet(() -> {
                    ReviewFindingResolution created = new ReviewFindingResolution();
                    created.setReview(review);
                    created.setPreviousFindingId(previous.getId());
                    review.getResolutions().add(created);
                    return created;
                });
        resolution.setReason(text);

        invalidateAssessment(review);
        review.bumpDraftRevision();
        return new ReviewDraftHandle(review.getId(), review.getOutput().getReference(),
                review.getDraftRevision());
    }

    /**
     * Makes the draft a follow-up of the pull request's previous finalized review of the same bot,
     * when there is one, and returns that review with its active findings.
     */
    @Transactional
    public Optional<PreviousReview> startFollowUp(long reviewId) {
        ReviewRecord review = requireMutableDraft(reviewId);
        WorkflowOutput output = review.getOutput();
        Optional<ReviewRecord> previous = reviewRepository.findEarlierFinalized(output.getGitIntegrationId(),
                        output.getBotId(), output.getRepoOwner(), output.getRepoName(), output.getPrNumber(),
                        output.getWorkflowKey(), output.getId(), PageRequest.of(0, 1))
                .stream().findFirst();
        previous.ifPresent(found -> review.setFollowUpOfReviewId(found.getId()));
        return previous.map(found -> {
            String reference = found.getOutput().getReference();
            List<PreviousReview.Finding> findings = activeFindings(found).stream()
                    .map(finding -> new PreviousReview.Finding(finding.getId(),
                            ReviewReferences.finding(reference, finding.getOrdinal()), finding.getSeverity(),
                            finding.getCategory(), finding.getTitle(), finding.getExplanation(),
                            finding.getRecommendation(), locations(finding)))
                    .toList();
            return new PreviousReview(found.getId(), reference, found.getHeadSha(), findings);
        });
    }

    /** For a follow-up draft: which previous findings are still open, carried over or resolved. */
    @Transactional(readOnly = true)
    public Optional<FollowUpProgress> findFollowUpProgress(long reviewId) {
        return reviewRepository.findById(reviewId).flatMap(this::followUpProgress);
    }

    private Optional<FollowUpProgress> followUpProgress(ReviewRecord review) {
        ReviewRecord previous = previousReview(review);
        if (previous == null) {
            return Optional.empty();
        }
        String previousReference = previous.getOutput().getReference();
        String reference = review.getOutput().getReference();
        List<ReviewFinding> active = activeFindings(review);
        List<FollowUpProgress.Entry> entries = activeFindings(previous).stream().map(finding -> {
            String carriedBy = active.stream()
                    .filter(current -> finding.getId().equals(current.getContinuesFindingId()))
                    .findFirst()
                    .map(current -> ReviewReferences.finding(reference, current.getOrdinal()))
                    .orElse(null);
            boolean resolved = review.getResolutions().stream()
                    .anyMatch(resolution -> finding.getId().equals(resolution.getPreviousFindingId()));
            FollowUpProgress.Status status = carriedBy != null ? FollowUpProgress.Status.CARRIED_OVER
                    : resolved ? FollowUpProgress.Status.RESOLVED : FollowUpProgress.Status.OPEN;
            return new FollowUpProgress.Entry(ReviewReferences.finding(previousReference, finding.getOrdinal()),
                    finding.getSeverity(), finding.getTitle(), status, carriedBy);
        }).toList();
        return Optional.of(new FollowUpProgress(previousReference, entries));
    }

    private ReviewRecord previousReview(ReviewRecord review) {
        return review.getFollowUpOfReviewId() == null ? null
                : reviewRepository.findById(review.getFollowUpOfReviewId()).orElse(null);
    }

    /** The active finding of the previous review {@code reference} names; refused otherwise. */
    private ReviewFinding previousFinding(ReviewRecord review, String reference, String field) {
        ReviewRecord previous = previousReview(review);
        if (previous == null) {
            throw new InvalidReviewContentException(field, "This review is not a follow-up: there is no "
                    + "previous review on this pull request whose findings could be carried over or resolved");
        }
        String previousReference = previous.getOutput().getReference();
        String wanted = reference == null ? "" : reference.strip().toUpperCase(Locale.ROOT);
        Matcher matcher = FINDING_REFERENCE.matcher(wanted);
        if (matcher.matches() && matcher.group(1).equals(previousReference)) {
            int ordinal = Integer.parseInt(matcher.group(2));
            Optional<ReviewFinding> match = activeFindings(previous).stream()
                    .filter(finding -> finding.getOrdinal() == ordinal).findFirst();
            if (match.isPresent()) {
                return match.get();
            }
        }
        throw new InvalidReviewContentException(field, "'" + reference + "' is not a finding of the previous "
                + "review " + previousReference + ". Its findings are: " + String.join(", ",
                activeFindings(previous).stream()
                        .map(finding -> ReviewReferences.finding(previousReference, finding.getOrdinal()))
                        .toList()));
    }

    /** Withdraws a finding without deleting it: the ordinal is never reused. */
    @Transactional
    public ReviewDraftHandle withdrawFinding(long reviewId, int ordinal, int findingRevision,
                                             String reason) {
        ReviewRecord review = requireMutableDraft(reviewId);
        ReviewFinding finding = findByOrdinal(review, ordinal);
        if (finding.isWithdrawn()) {
            throw new ReviewDraftConflictException("Finding " + ordinal + " is already withdrawn",
                    review.getDraftRevision());
        }
        if (finding.getRevision() != findingRevision) {
            throw new ReviewDraftConflictException("Finding " + ordinal + " is at revision "
                    + finding.getRevision() + ", not " + findingRevision,
                    review.getDraftRevision());
        }
        finding.setWithdrawn(true);
        finding.setWithdrawalReason(requireText(reason, MAX_WITHDRAWAL_REASON_CHARS, "reason"));
        finding.setRevision(finding.getRevision() + 1);

        invalidateAssessment(review);
        review.bumpDraftRevision();
        return new ReviewDraftHandle(review.getId(), review.getOutput().getReference(),
                review.getDraftRevision());
    }

    /**
     * Sets the overall assessment and binds it to the current finding-set revision. The
     * conclusion must agree with the active findings; an inconclusive review must state
     * what it did not verify.
     */
    @Transactional
    public ReviewDraftHandle setAssessment(long reviewId, int expectedDraftRevision,
                                           AssessmentDraft draft) {
        ReviewRecord review = requireDraftAtRevision(reviewId, expectedDraftRevision);
        if (draft == null || draft.conclusion() == null) {
            throw new InvalidReviewContentException("conclusion", "A conclusion is required");
        }
        int activeFindings = activeFindings(review).size();
        switch (draft.conclusion()) {
            case FINDINGS_PRESENT -> {
                if (activeFindings == 0) {
                    throw new InvalidReviewContentException("conclusion",
                            "FINDINGS_PRESENT requires at least one active finding");
                }
            }
            case NO_FINDINGS -> {
                if (activeFindings > 0) {
                    throw new InvalidReviewContentException("conclusion",
                            "NO_FINDINGS contradicts the " + activeFindings + " active finding(s)");
                }
            }
            case INCONCLUSIVE -> {
                // an inconclusive review must say what it could not verify
            }
        }
        String limitations = optionalText(draft.limitations(), MAX_LIMITATIONS_CHARS, "limitations");
        if (draft.conclusion() == ReviewConclusion.INCONCLUSIVE && limitations == null) {
            throw new InvalidReviewContentException("limitations",
                    "An inconclusive review must state its limitations");
        }

        ReviewAssessment assessment = review.getAssessment();
        if (assessment == null) {
            assessment = new ReviewAssessment();
            assessment.setReview(review);
            review.setAssessment(assessment);
        }
        assessment.setSummary(requireText(draft.summary(), MAX_SUMMARY_CHARS, "summary"));
        assessment.setConclusion(draft.conclusion());
        assessment.setReviewedAreas(optionalText(draft.reviewedAreas(), MAX_REVIEWED_AREAS_CHARS,
                "reviewedAreas"));
        assessment.setLimitations(limitations);
        assessment.setAssessedRevision(review.getDraftRevision() + 1);

        review.bumpDraftRevision();
        return new ReviewDraftHandle(review.getId(), review.getOutput().getReference(),
                review.getDraftRevision());
    }

    /**
     * Freezes the draft in one transaction: revision, finding count, completeness and
     * assessment freshness are re-checked, then severity totals and the content hash are
     * computed from the persisted rows. Nothing can change a finalized review afterwards.
     */
    @Transactional
    public FinalizedReview finalizeReview(long reviewId, int expectedDraftRevision,
                                          int expectedFindingCount) {
        ReviewRecord review = reviewRepository.findById(reviewId)
                .orElseThrow(() -> new InvalidReviewContentException("review",
                        "Unknown review " + reviewId));
        if (!review.isMutable()) {
            throw new ReviewDraftConflictException("Review " + reviewId + " is already "
                    + review.getState(), review.getDraftRevision());
        }
        if (review.getDraftRevision() != expectedDraftRevision) {
            throw new ReviewDraftConflictException("Draft revision is " + review.getDraftRevision()
                    + ", not " + expectedDraftRevision, review.getDraftRevision());
        }
        List<ReviewFinding> active = activeFindings(review);
        if (active.size() != expectedFindingCount) {
            throw new ReviewDraftConflictException("Draft has " + active.size()
                    + " active finding(s), not " + expectedFindingCount,
                    review.getDraftRevision());
        }
        ReviewAssessment assessment = review.getAssessment();
        if (assessment == null) {
            throw new InvalidReviewContentException("assessment",
                    "An assessment is required before completing the review");
        }
        if (assessment.getAssessedRevision() != review.getDraftRevision()) {
            throw new InvalidReviewContentException("assessment",
                    "The assessment does not cover the current finding set; set it again");
        }
        if (assessment.getConclusion() == ReviewConclusion.INCONCLUSIVE
                && assessment.getLimitations() == null) {
            throw new InvalidReviewContentException("limitations",
                    "An inconclusive review must state its limitations");
        }
        if (assessment.getConclusion() == ReviewConclusion.NO_FINDINGS && !active.isEmpty()) {
            throw new InvalidReviewContentException("conclusion",
                    "NO_FINDINGS contradicts the " + active.size() + " active finding(s)");
        }
        if (assessment.getConclusion() == ReviewConclusion.FINDINGS_PRESENT && active.isEmpty()) {
            throw new InvalidReviewContentException("conclusion",
                    "FINDINGS_PRESENT requires at least one active finding");
        }
        List<String> open = followUpProgress(review).map(FollowUpProgress::open).orElse(List.of());
        if (!open.isEmpty()) {
            throw new InvalidReviewContentException("previousFindings", "This is a follow-up review: "
                    + "account for every finding of the previous review before completing. Still open: "
                    + String.join(", ", open) + ". Check each one at the current head, then carry it over "
                    + "with `continues` on review-upsert-finding if it is still present, or resolve it with "
                    + "review-resolve-finding and the reason it is fixed.");
        }

        review.setState(ReviewState.FINALIZED);
        review.setFinalizedAt(Instant.now());
        FinalizedReview finalized = toFinalized(review);
        review.setContentHash(hash(finalized));
        try {
            matchAgainstEarlierReview(review, active);
        } catch (RuntimeException e) {
            // Matching is reporting metadata (Review quality page); never block publishing the review.
            log.warn("Could not match the findings of review {} against the previous review: {}",
                    review.getId(), e.toString());
            review.setFingerprinted(false);
        }
        log.debug("Finalized review {} with {} finding(s)", finalized.reference(),
                finalized.findings().size());
        return toFinalized(review);
    }

    /**
     * Records the workflow run (AI usage) a review ran in, for the cost figures of the Review
     * quality page. The first link wins; a review is never moved to another run.
     */
    @Transactional
    public void linkWorkflowRun(long reviewId, Long workflowRunId) {
        if (workflowRunId == null) {
            return;
        }
        reviewRepository.findById(reviewId).map(ReviewRecord::getOutput)
                .filter(output -> output.getWorkflowRunId() == null)
                .ifPresent(output -> output.setWorkflowRunId(workflowRunId));
    }

    /**
     * Fingerprints the findings of a review being finalized and links each to the finding of the
     * pull request's previous finalized review it continues ({@link FindingMatcher}).
     * <p>
     * Runs after the content hash is computed: the columns written here (fingerprint, previous and
     * origin finding, the record's {@code fingerprinted} flag) must stay out of {@link FinalizedReview}
     * and {@link #hash(FinalizedReview)}. Everything is computed before the first finding is changed,
     * so a failure leaves no finding half-matched.
     */
    private void matchAgainstEarlierReview(ReviewRecord review, List<ReviewFinding> active) {
        WorkflowOutput output = review.getOutput();
        ReviewRecord followedUp = previousReview(review);
        List<ReviewFinding> previous;
        if (followedUp != null) {
            previous = activeFindings(followedUp);
        } else {
            previous = output == null || output.getId() == null ? List.of()
                    : reviewRepository.findEarlierFinalized(output.getGitIntegrationId(), output.getBotId(),
                            output.getRepoOwner(), output.getRepoName(), output.getPrNumber(),
                            output.getWorkflowKey(), output.getId(), PageRequest.of(0, 1))
                    .stream().findFirst().map(StructuredReviewService::activeFindings).orElse(List.of());
        }
        Map<Long, ReviewFinding> previousById = new HashMap<>();
        previous.forEach(finding -> previousById.put(finding.getId(), finding));
        // A follow-up declared which previous finding each one carries over; only a first review
        // after an earlier one (without that declaration) falls back to the heuristic.
        Map<Long, Long> matches = new HashMap<>();
        if (followedUp != null) {
            active.stream().filter(finding -> finding.getContinuesFindingId() != null)
                    .forEach(finding -> matches.put(finding.getId(), finding.getContinuesFindingId()));
        } else {
            matches.putAll(FindingMatcher.match(candidates(active), candidates(previous)));
        }
        Map<ReviewFinding, String> fingerprints = new HashMap<>();
        for (ReviewFinding finding : active) {
            ReviewFindingLocation first = firstLocation(finding);
            fingerprints.put(finding, FindingMatcher.fingerprint(first == null ? null : first.getPath(),
                    finding.getCategory(), finding.getTitle()));
        }
        for (ReviewFinding finding : active) {
            finding.setFingerprint(fingerprints.get(finding));
            ReviewFinding continued = previousById.get(matches.get(finding.getId()));
            finding.setPreviousFindingId(continued == null ? null : continued.getId());
            finding.setOriginFindingId(continued == null ? finding.getId()
                    : continued.getOriginFindingId() != null ? continued.getOriginFindingId() : continued.getId());
        }
        review.setFingerprinted(true);
    }

    private static List<FindingMatcher.Candidate> candidates(List<ReviewFinding> findings) {
        return findings.stream().filter(finding -> finding.getId() != null).map(finding -> {
            ReviewFindingLocation first = firstLocation(finding);
            return new FindingMatcher.Candidate(finding.getId(), finding.getOriginFindingId(),
                    finding.getCategory(), finding.getTitle(), first == null ? null : first.getPath(),
                    first == null ? null : first.getStartLine(), first == null ? null : first.getEndLine());
        }).toList();
    }

    private static ReviewFindingLocation firstLocation(ReviewFinding finding) {
        List<ReviewFindingLocation> locations = finding.getLocations();
        return locations == null || locations.isEmpty() ? null : locations.getFirst();
    }

    private static String clip(String value, int max) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.length() <= max ? trimmed : trimmed.substring(0, max);
    }

    private static Integer nonNegative(Integer value) {
        return value == null || value < 0 ? null : value;
    }

    /**
     * Closes a draft that will never be finalized, so a later attempt cannot append to it.
     * A finalized review is never rewritten; only a draft can move to FAILED, CANCELLED or
     * ABANDONED, and any other target is a programming error.
     */
    @Transactional
    public void closeDraft(long reviewId, ReviewState target) {
        if (target == ReviewState.DRAFT || target == ReviewState.FINALIZED) {
            throw new InvalidReviewContentException("state",
                    "A draft can only be closed as FAILED, CANCELLED or ABANDONED");
        }
        reviewRepository.findById(reviewId).filter(ReviewRecord::isMutable).ifPresent(review -> {
            review.setState(target);
            log.info("Review draft {} closed as {}", reviewId, target);
        });
    }

    @Transactional(readOnly = true)
    public Optional<FinalizedReview> findFinalizedByReference(String outputReference) {
        if (outputReference == null || outputReference.isBlank()) {
            return Optional.empty();
        }
        return outputRepository.findByReference(outputReference.trim())
                .flatMap(output -> reviewRepository.findByOutputId(output.getId()))
                .filter(record -> record.getState() == ReviewState.FINALIZED)
                .map(this::toFinalized);
    }

    /** Records what was posted on the lines of the given findings of the review. */
    @Transactional
    public void markPostedInline(String outputReference, Collection<String> findingReferences,
                                 InlineContent content) {
        findRecord(outputReference).map(StructuredReviewService::activeFindings).orElse(List.of()).stream()
                .filter(finding -> findingReferences.contains(
                        ReviewReferences.finding(outputReference, finding.getOrdinal())))
                .forEach(finding -> finding.setInlineContent(content));
    }

    /**
     * The comments the review's findings already have on the pull request's lines, by finding
     * reference: their own, or the latest one of the earlier findings they carry over.
     */
    @Transactional(readOnly = true)
    public Map<String, PostedInline> findPostedInline(String outputReference) {
        Map<String, PostedInline> posted = new HashMap<>();
        findRecord(outputReference).ifPresent(review -> activeFindings(review).forEach(finding ->
                postedInline(review, finding).ifPresent(comment ->
                        posted.put(ReviewReferences.finding(outputReference, finding.getOrdinal()), comment))));
        return posted;
    }

    private Optional<PostedInline> postedInline(ReviewRecord review, ReviewFinding finding) {
        if (finding.getInlineContent() != null) {
            return Optional.of(new PostedInline(
                    ReviewReferences.finding(review.getOutput().getReference(), finding.getOrdinal()),
                    finding.getInlineContent(),
                    finding.getSuggestion() == null ? null : finding.getSuggestion().toModel()));
        }
        ReviewRecord previous = previousReview(review);
        return continuedFinding(previous, finding).flatMap(earlier -> postedInline(previous, earlier));
    }

    private static Optional<ReviewFinding> continuedFinding(ReviewRecord previous, ReviewFinding finding) {
        if (previous == null || finding.getContinuesFindingId() == null) {
            return Optional.empty();
        }
        return previous.getFindings().stream()
                .filter(earlier -> earlier.getId().equals(finding.getContinuesFindingId()))
                .findFirst();
    }

    /**
     * The findings with a comment on the pull request's lines that the follow-up review found fixed:
     * the previous review's findings it resolved, and the earlier ones those carried over.
     */
    @Transactional(readOnly = true)
    public List<String> findInlineOfResolved(String outputReference) {
        List<String> posted = new ArrayList<>();
        findRecord(outputReference).ifPresent(review -> {
            ReviewRecord previous = previousReview(review);
            review.getResolutions().forEach(resolution -> previous.getFindings().stream()
                    .filter(finding -> finding.getId().equals(resolution.getPreviousFindingId()))
                    .forEach(finding -> collectInline(previous, finding, posted)));
        });
        return posted;
    }

    private void collectInline(ReviewRecord review, ReviewFinding finding, List<String> posted) {
        if (finding.getInlineContent() != null) {
            posted.add(ReviewReferences.finding(review.getOutput().getReference(), finding.getOrdinal()));
        }
        ReviewRecord previous = previousReview(review);
        continuedFinding(previous, finding).ifPresent(earlier -> collectInline(previous, earlier, posted));
    }

    private Optional<ReviewRecord> findRecord(String outputReference) {
        return outputRepository.findByReference(outputReference)
                .flatMap(output -> reviewRepository.findByOutputId(output.getId()));
    }

    /** Draft snapshot for a later re-read, e.g. after a conflict or a context compaction. */
    @Transactional(readOnly = true)
    public Optional<DraftSnapshot> findDraft(long reviewId) {
        return reviewRepository.findById(reviewId).map(StructuredReviewService::toSnapshot);
    }

    /**
     * Persisted scope of one review. The review-tool layer compares it with its trusted
     * invocation before applying anything, so a tool call cannot reach another bot's,
     * repository's or pull request's review.
     */
    @Transactional(readOnly = true)
    public Optional<ReviewScope> findScope(long reviewId) {
        return reviewRepository.findById(reviewId).map(review -> {
            WorkflowOutput output = review.getOutput();
            return new ReviewScope(review.getId(), output.getReference(), output.getBotId(),
                    output.getGitIntegrationId(), output.getRepoOwner(), output.getRepoName(),
                    output.getPrNumber(), output.getPrWorkflowRunId(), output.getInvocationId(),
                    review.getState());
        });
    }

    private static DraftSnapshot toSnapshot(ReviewRecord review) {
        String reference = review.getOutput().getReference();
        List<DraftSnapshot.FindingSummary> findings = activeFindings(review).stream()
                .map(finding -> new DraftSnapshot.FindingSummary(
                        ReviewReferences.finding(reference, finding.getOrdinal()),
                        finding.getOrdinal(), finding.getClientKey(), finding.getRevision(),
                        finding.getSeverity(), finding.getTitle()))
                .toList();
        ReviewAssessment assessment = review.getAssessment();
        boolean assessed = assessment != null
                && assessment.getAssessedRevision() == review.getDraftRevision();
        return new DraftSnapshot(review.getId(), reference, review.getState(),
                review.getDraftRevision(), findings,
                assessment == null ? null : assessment.getConclusion(),
                assessment == null ? null : assessment.getSummary(), assessed);
    }

    private FinalizedReview toFinalized(ReviewRecord review) {
        String reference = review.getOutput().getReference();
        ReviewRecord previous = previousReview(review);
        Map<Long, ReviewFinding> previousById = new HashMap<>();
        if (previous != null) {
            previous.getFindings().forEach(finding -> previousById.put(finding.getId(), finding));
        }
        String previousReference = previous == null ? null : previous.getOutput().getReference();
        List<FinalizedReview.Finding> findings = activeFindings(review).stream()
                .map(finding -> new FinalizedReview.Finding(
                        ReviewReferences.finding(reference, finding.getOrdinal()),
                        finding.getSeverity(), finding.getCategory(), finding.getTitle(),
                        finding.getExplanation(), finding.getImpact(), finding.getRecommendation(),
                        locations(finding),
                        Optional.ofNullable(previousById.get(finding.getContinuesFindingId()))
                                .map(continued -> ReviewReferences.finding(previousReference, continued.getOrdinal()))
                                .orElse(null),
                        finding.getSuggestion() == null ? null : finding.getSuggestion().toModel()))
                .toList();
        FinalizedReview.FollowUp followUp = null;
        if (previous != null) {
            List<FinalizedReview.Resolved> resolved = activeFindings(previous).stream()
                    .flatMap(finding -> review.getResolutions().stream()
                            .filter(resolution -> finding.getId().equals(resolution.getPreviousFindingId()))
                            .findFirst()
                            .map(resolution -> new FinalizedReview.Resolved(
                                    ReviewReferences.finding(previousReference, finding.getOrdinal()),
                                    finding.getSeverity(), finding.getTitle(), resolution.getReason()))
                            .stream())
                    .toList();
            followUp = new FinalizedReview.FollowUp(previousReference, resolved);
        }
        ReviewAssessment assessment = review.getAssessment();
        return new FinalizedReview(reference, ReviewReferences.assessment(reference),
                assessment == null ? ReviewConclusion.INCONCLUSIVE : assessment.getConclusion(),
                assessment == null ? "" : assessment.getSummary(),
                assessment == null ? null : assessment.getReviewedAreas(),
                assessment == null ? null : assessment.getLimitations(),
                review.getServerCoverageNote(),
                FinalizedReview.SeverityCounts.of(findings),
                findings,
                review.getContentHash(),
                followUp);
    }

    private static List<FinalizedReview.Location> locations(ReviewFinding finding) {
        return finding.getLocations().stream()
                .map(location -> new FinalizedReview.Location(location.getPath(), location.getSide(),
                        location.getStartLine(), location.getEndLine(), location.getDescription()))
                .toList();
    }

    /**
     * Canonical, order-independent-of-display serialization of the finalized content. The
     * renderer may change without changing this hash; content changes must change it.
     */
    static String hash(FinalizedReview review) {
        StringBuilder canonical = new StringBuilder();
        canonical.append("schema=").append(SCHEMA_VERSION).append('\n');
        canonical.append("review=").append(review.reference()).append('\n');
        canonical.append("conclusion=").append(review.conclusion()).append('\n');
        canonical.append("summary=").append(TextSupport.nullToEmpty(review.summary())).append('\n');
        canonical.append("reviewedAreas=").append(TextSupport.nullToEmpty(review.reviewedAreas())).append('\n');
        canonical.append("limitations=").append(TextSupport.nullToEmpty(review.limitations())).append('\n');
        for (FinalizedReview.Finding finding : review.findings()) {
            canonical.append("finding|").append(finding.reference()).append('|')
                    .append(finding.severity()).append('|')
                    .append(finding.category()).append('|')
                    .append(finding.title()).append('|')
                    .append(finding.explanation()).append('|')
                    .append(finding.impact()).append('|')
                    .append(finding.recommendation()).append('\n');
            for (FinalizedReview.Location location : finding.locations()) {
                canonical.append("location|").append(location.path()).append('|')
                        .append(location.side()).append('|')
                        .append(location.startLine() == null ? "" : location.startLine()).append('|')
                        .append(location.endLine() == null ? "" : location.endLine()).append('|')
                        .append(location.description()).append('\n');
            }
            // Written only when present, so the hash of a review without them is unchanged.
            if (finding.continues() != null) {
                canonical.append("continues|").append(finding.continues()).append('\n');
            }
            if (finding.suggestion() != null) {
                CodeSuggestion suggestion = finding.suggestion();
                canonical.append("suggestion|").append(suggestion.path()).append('|')
                        .append(suggestion.startLine()).append('|').append(suggestion.endLine()).append('\n')
                        .append(suggestion.toDiff());
            }
        }
        if (review.followUp() != null) {
            canonical.append("followUpOf=").append(review.followUp().previousReference()).append('\n');
            for (FinalizedReview.Resolved resolved : review.followUp().resolved()) {
                canonical.append("resolved|").append(resolved.reference()).append('|')
                        .append(resolved.reason()).append('\n');
            }
        }
        return Digests.sha256Hex(canonical.toString());
    }

    private ReviewRecord requireMutableDraft(long reviewId) {
        ReviewRecord review = reviewRepository.findById(reviewId)
                .orElseThrow(() -> new InvalidReviewContentException("review",
                        "Unknown review " + reviewId));
        if (!review.isMutable()) {
            throw new ReviewDraftConflictException("Review " + reviewId + " is already "
                    + review.getState(), review.getDraftRevision());
        }
        return review;
    }

    private ReviewRecord requireDraftAtRevision(long reviewId, int expectedDraftRevision) {
        ReviewRecord review = requireMutableDraft(reviewId);
        if (review.getDraftRevision() != expectedDraftRevision) {
            throw new ReviewDraftConflictException("Draft revision is " + review.getDraftRevision()
                    + ", not " + expectedDraftRevision, review.getDraftRevision());
        }
        return review;
    }

    private static void invalidateAssessment(ReviewRecord review) {
        ReviewAssessment assessment = review.getAssessment();
        if (assessment != null) {
            assessment.setAssessedRevision(ReviewAssessment.STALE_REVISION);
        }
    }

    private static List<ReviewFinding> activeFindings(ReviewRecord review) {
        return review.getFindings().stream()
                .filter(finding -> !finding.isWithdrawn())
                .sorted(Comparator.comparingInt(ReviewFinding::getOrdinal))
                .toList();
    }

    private static ReviewFinding findByClientKey(ReviewRecord review, String clientKey) {
        return review.getFindings().stream()
                .filter(finding -> clientKey.equals(finding.getClientKey()))
                .findFirst().orElse(null);
    }

    private static ReviewFinding findActiveByClientKey(ReviewRecord review, String clientKey) {
        ReviewFinding finding = findByClientKey(review, clientKey);
        return finding == null || finding.isWithdrawn() ? null : finding;
    }

    private static ReviewFinding findByOrdinal(ReviewRecord review, int ordinal) {
        return review.getFindings().stream()
                .filter(finding -> finding.getOrdinal() == ordinal)
                .findFirst()
                .orElseThrow(() -> new InvalidReviewContentException("finding",
                        "Unknown finding ordinal " + ordinal));
    }

    private static int nextOrdinal(ReviewRecord review) {
        return review.getFindings().stream().mapToInt(ReviewFinding::getOrdinal).max().orElse(0) + 1;
    }

    /**
     * Brings the finding's evidence rows in line with {@code locations}, reusing the row that already
     * holds a position instead of deleting it and inserting its replacement.
     *
     * <p>Delete-then-insert is wrong here: Hibernate executes inserts before deletes within one
     * flush, so re-writing position 0 of an existing finding inserted a new row while the old one
     * was still there and hit {@code uk_review_finding_locations_position}. Reconciling in place also
     * keeps a location's identity stable across corrections, which is what the review record promises.
     * Surplus positions are removed last and never overlap the positions being written.</p>
     */
    private static void replaceLocations(ReviewFinding finding, List<LocationDraft> locations) {
        List<ReviewFindingLocation> existing = finding.getLocations();
        int position = 0;
        for (LocationDraft draft : locations) {
            ReviewFindingLocation location = position < existing.size()
                    ? existing.get(position) : null;
            if (location == null) {
                location = new ReviewFindingLocation();
                location.setFinding(finding);
                location.setPosition(position);
                existing.add(location);
            }
            location.setPath(draft.path().trim());
            location.setSide(draft.side());
            location.setStartLine(draft.startLine());
            location.setEndLine(draft.endLine());
            location.setDescription(requireText(draft.description(), MAX_LOCATION_DESCRIPTION_CHARS,
                    "evidence"));
            position++;
        }
        if (existing.size() > locations.size()) {
            existing.subList(locations.size(), existing.size()).clear();
        }
    }

    private static void validateLocations(List<LocationDraft> locations) {
        for (LocationDraft location : locations) {
            if (location == null || location.side() == null) {
                throw new InvalidReviewContentException("evidence",
                        "Every source location needs a side (BASE or HEAD)");
            }
            String path = requireText(location.path(), MAX_PATH_CHARS, "path");
            if (path.startsWith("/") || path.contains("\\") || path.contains("..")) {
                throw new InvalidReviewContentException("path",
                        "Source locations must be repository-relative paths without '..': " + path);
            }
            Integer start = location.startLine();
            Integer end = location.endLine();
            if ((start != null && start < 1) || (end != null && end < 1)) {
                throw new InvalidReviewContentException("line",
                        "Line numbers start at 1: " + path);
            }
            if (end != null && start == null) {
                throw new InvalidReviewContentException("line",
                        "An end line requires a start line: " + path);
            }
            if (start != null && end != null && end < start) {
                throw new InvalidReviewContentException("line",
                        "The end line " + end + " precedes the start line " + start + ": " + path);
            }
        }
    }

    private static ReviewSeverity requireSeverity(ReviewSeverity severity) {
        if (severity == null) {
            throw new InvalidReviewContentException("severity",
                    "A severity is required (BLOCKER, MEDIUM or LOW)");
        }
        return severity;
    }

    private static <T> T requireValue(T value, String field) {
        if (value == null) {
            throw new InvalidReviewContentException(field, "A value is required");
        }
        return value;
    }

    private static String requireText(String value, int maxChars, String field) {
        String trimmed = value == null ? "" : value.strip();
        if (trimmed.isEmpty()) {
            throw new InvalidReviewContentException(field, "A value is required");
        }
        if (trimmed.length() > maxChars) {
            throw new InvalidReviewContentException(field,
                    "At most " + maxChars + " characters are allowed (got " + trimmed.length() + ")");
        }
        return trimmed;
    }

    private static String optionalText(String value, int maxChars, String field) {
        String trimmed = value == null ? "" : value.strip();
        if (trimmed.length() > maxChars) {
            throw new InvalidReviewContentException(field,
                    "At most " + maxChars + " characters are allowed (got " + trimmed.length() + ")");
        }
        return trimmed.isEmpty() ? null : trimmed;
    }
}
