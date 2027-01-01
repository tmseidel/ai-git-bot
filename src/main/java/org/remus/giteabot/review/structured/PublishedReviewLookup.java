package org.remus.giteabot.review.structured;

import lombok.RequiredArgsConstructor;
import org.remus.giteabot.review.structured.entity.ReviewAssessment;
import org.remus.giteabot.review.structured.entity.ReviewFinding;
import org.remus.giteabot.review.structured.entity.ReviewFindingLocation;
import org.remus.giteabot.review.structured.entity.ReviewRecord;
import org.remus.giteabot.review.structured.entity.WorkflowOutput;
import org.remus.giteabot.review.structured.model.CodeSuggestion;
import org.remus.giteabot.review.structured.model.PublishedFinding;
import org.remus.giteabot.review.structured.model.ReviewSeverity;
import org.remus.giteabot.review.structured.model.ReviewState;
import org.remus.giteabot.util.TextSupport;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/**
 * Read access to the reviews this bot already published on a pull request — what a follow-up agent
 * uses to resolve a reference instead of being handed a static digest of everything.
 *
 * <p>Every lookup is bound to the caller's own scope (integration, bot, repository, pull request), so
 * a guessed reference from another repository simply does not exist here. Only finalized reviews are
 * visible, and withdrawn findings are omitted: they were retracted before publication, so describing
 * them would misrepresent what was posted.</p>
 *
 * <p>All results are bounded, because a tool result is prompt text: a call returns either the
 * reviews' index, one target in full, or the matching findings, and says so when it had to stop.</p>
 */
@Service
@RequiredArgsConstructor
public class PublishedReviewLookup {

    static final int MAX_REVIEWS_SCANNED = 25;
    static final int MAX_LISTED_REVIEWS = 10;
    static final int MAX_LISTED_FINDINGS = 6;
    static final int MAX_SEARCH_HITS = 10;
    static final int MAX_TEXT_CHARS = 6_000;
    static final int MAX_FIELD_CHARS = 600;

    private final WorkflowOutputRepository outputRepository;
    private final ReviewRecordRepository reviewRepository;

    /** One published review, as far as a lookup needs to know it. */
    private record Published(WorkflowOutput output, ReviewRecord record) {

        List<ReviewFinding> activeFindings() {
            return record.getFindings().stream().filter(finding -> !finding.isWithdrawn()).toList();
        }
    }

    /** The reviews published on this pull request, newest first, with their finding references. */
    @Transactional(readOnly = true)
    public String list(Long gitIntegrationId, Long botId, String repoOwner, String repoName,
                       Long prNumber) {
        List<Published> published = published(gitIntegrationId, botId, repoOwner, repoName, prNumber);
        if (published.isEmpty()) {
            return "No agentic review has been published on this pull request yet.";
        }
        StringBuilder out = new StringBuilder("Agentic reviews published on this pull request, newest "
                + "first:\n");
        int listed = 0;
        for (Published review : published) {
            if (listed == MAX_LISTED_REVIEWS) {
                out.append("\nMore reviews exist; ask for a specific reference.\n");
                break;
            }
            out.append("\nReview ").append(review.output().getReference())
                    .append(" · ").append(conclusionOf(review)).append(" · ")
                    .append(countsOf(review)).append('\n');
            List<ReviewFinding> findings = review.activeFindings();
            for (ReviewFinding finding : findings.subList(0, Math.min(MAX_LISTED_FINDINGS,
                    findings.size()))) {
                out.append("  - ").append(finding.getReference()).append(" \u00B7 ")
                        .append(finding.getSeverity()).append(" · ")
                        .append(TextSupport.collapseWhitespace(finding.getTitle())).append('\n');
            }
            if (findings.size() > MAX_LISTED_FINDINGS) {
                out.append("  - … ").append(findings.size() - MAX_LISTED_FINDINGS)
                        .append(" more finding(s)\n");
            }
            listed++;
        }
        out.append("\nRead one with `reference`: O<number> for the review, O<number>-F<number> for a "
                + "finding, O<number>-A for its assessment.");
        return bound(out);
    }

    /** One target in full: the review, a single finding, or the assessment. */
    @Transactional(readOnly = true)
    public String byReference(Long gitIntegrationId, Long botId, String repoOwner, String repoName,
                              Long prNumber, String reference) {
        Optional<FeedbackTargetView> target = FeedbackTargetView.parse(reference);
        if (target.isEmpty()) {
            return "'" + reference + "' is not a review reference. They look like O12, O12-F3 or O12-A.";
        }
        Published published = published(gitIntegrationId, botId, repoOwner, repoName, prNumber).stream()
                .filter(candidate -> candidate.output().getReference()
                        .equalsIgnoreCase(target.get().outputReference()))
                .findFirst()
                .orElse(null);
        if (published == null) {
            return "No review " + target.get().outputReference()
                    + " is available on this pull request.";
        }
        StringBuilder out = new StringBuilder();
        switch (target.get().kind()) {
            case REVIEW -> {
                out.append(reviewBlock(published, true));
            }
            case ASSESSMENT -> {
                out.append(assessmentBlock(published));
            }
            case FINDING -> {
                ReviewFinding finding = published.activeFindings().stream()
                        .filter(candidate -> candidate.getOrdinal() == target.get().ordinal())
                        .findFirst()
                        .orElse(null);
                if (finding == null) {
                    return "Finding " + reference + " is not part of review "
                            + published.output().getReference()
                            + " (it may have been withdrawn before publication).";
                }
                out.append(findingBlock(latestVersion(finding), true));
            }
        }
        return bound(out);
    }

    /** Findings whose title, explanation, category or path contains {@code query}. */
    @Transactional(readOnly = true)
    public String search(Long gitIntegrationId, Long botId, String repoOwner, String repoName,
                         Long prNumber, String query) {
        String needle = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        if (needle.isEmpty()) {
            return "Pass `query` (text to search for) or `reference`, or call without arguments to "
                    + "list the published reviews.";
        }
        StringBuilder out = new StringBuilder();
        int hits = 0;
        Set<Long> listed = new HashSet<>();
        for (Published review : published(gitIntegrationId, botId, repoOwner, repoName, prNumber)) {
            for (ReviewFinding finding : review.activeFindings()) {
                if (listed.contains(finding.originId()) || !matches(finding, needle)) {
                    continue;
                }
                if (hits == MAX_SEARCH_HITS) {
                    out.append("\nMore findings match; narrow the query.\n");
                    return bound(out);
                }
                out.append("- ").append(finding.getReference()).append(" · ")
                        .append(finding.getSeverity()).append(" · ")
                        .append(TextSupport.collapseWhitespace(finding.getTitle())).append('\n');
                finding.getLocations().stream().findFirst()
                        .map(PublishedReviewLookup::describeLocation).ifPresent(location -> out.append("  at ").append(location).append('\n'));
                listed.add(finding.originId());
                hits++;
            }
        }
        if (hits == 0) {
            return "No published finding matches '" + query + "' on this pull request.";
        }
        out.append("\nRead one with `reference`, for example ").append("O12-F1")
                .append(" (use the reference shown above).");
        return bound(out);
    }

    /**
     * One active finding of a review published on this pull request, for workflows that act on it
     * ({@code @bot fix O12-F3}), as the newest review that reports it describes it. Unlike the other
     * lookups this one is not limited to one bot: the reviewing bot and the fixing bot are often
     * different accounts on the same Git host, so the finding may come from any bot whose Git
     * integration is one of {@code gitIntegrationIds} (the integrations of the caller's host).
     * Repository and pull request must match.
     *
     * <p>Empty when {@code reference} is not a finding reference ({@code O12}, {@code O12-A},
     * text), or when it names no active finding of a finalized agentic review on this pull request
     * of that host — unknown, withdrawn before publication, a draft, or from another pull request,
     * repository or host.</p>
     */
    @Transactional(readOnly = true)
    public Optional<PublishedFinding> finding(Collection<Long> gitIntegrationIds, String repoOwner,
                                              String repoName, Long prNumber, String reference) {
        Optional<FeedbackTargetView> target = FeedbackTargetView.parse(reference)
                .filter(view -> view.kind() == FeedbackTargetView.Kind.FINDING);
        if (target.isEmpty() || gitIntegrationIds == null || gitIntegrationIds.isEmpty()
                || repoOwner == null || repoName == null || prNumber == null) {
            return Optional.empty();
        }
        return outputRepository.findByReference(target.get().outputReference())
                .filter(output -> gitIntegrationIds.contains(output.getGitIntegrationId())
                        && repoOwner.equalsIgnoreCase(output.getRepoOwner())
                        && repoName.equalsIgnoreCase(output.getRepoName())
                        && prNumber.equals(output.getPrNumber())
                        && StructuredReviewService.WORKFLOW_KEY.equals(output.getWorkflowKey()))
                .flatMap(output -> reviewRepository.findByOutputId(output.getId())
                        .filter(record -> record.getState() == ReviewState.FINALIZED)
                        .map(record -> new Published(output, record)))
                .flatMap(review -> review.activeFindings().stream()
                        .filter(finding -> finding.getOrdinal() == target.get().ordinal())
                        .findFirst()
                        .map(finding -> toPublishedFinding(latestVersion(finding))));
    }

    // ------------------------------------------------------------------ internals

    /** The finding as the newest review that still reports it describes it. */
    private ReviewFinding latestVersion(ReviewFinding finding) {
        return reviewRepository.findVersions(finding.originId()).stream().findFirst().orElse(finding);
    }

    private static PublishedFinding toPublishedFinding(ReviewFinding finding) {
        List<PublishedFinding.Location> locations = finding.getLocations().stream()
                .map(location -> new PublishedFinding.Location(location.getPath(), location.getSide(),
                        location.getStartLine(), location.getEndLine(), location.getDescription()))
                .toList();
        return new PublishedFinding(finding.getReference(), finding.getSeverity(),
                finding.getCategory(), finding.getTitle(), finding.getExplanation(), finding.getImpact(),
                finding.getRecommendation(), locations,
                finding.getSuggestion() == null ? null : finding.getSuggestion().toModel());
    }

    private List<Published> published(Long gitIntegrationId, Long botId, String repoOwner,
                                      String repoName, Long prNumber) {
        if (gitIntegrationId == null || botId == null || repoOwner == null || repoName == null
                || prNumber == null) {
            return List.of();
        }
        List<WorkflowOutput> outputs = outputRepository.findByScope(gitIntegrationId, botId, repoOwner,
                repoName, prNumber, StructuredReviewService.WORKFLOW_KEY,
                PageRequest.of(0, MAX_REVIEWS_SCANNED));
        if (outputs == null || outputs.isEmpty()) {
            return List.of();
        }
        List<Published> published = new ArrayList<>();
        for (WorkflowOutput output : outputs) {
            ReviewRecord record = reviewRepository.findByOutputId(output.getId()).orElse(null);
            if (record != null && record.getState() == ReviewState.FINALIZED) {
                published.add(new Published(output, record));
            }
        }
        return published;
    }

    private String reviewBlock(Published published, boolean withFindings) {
        StringBuilder out = new StringBuilder();
        out.append("Review ").append(published.output().getReference()).append(" · ")
                .append(conclusionOf(published)).append(" · ").append(countsOf(published))
                .append('\n');
        out.append(assessmentBlock(published));
        if (withFindings) {
            List<ReviewFinding> findings = published.activeFindings();
            if (findings.isEmpty()) {
                out.append("\nNo active findings.\n");
            } else {
                out.append("\nFindings:\n");
                for (ReviewFinding finding : findings) {
                    out.append('\n').append(findingBlock(finding, false));
                }
            }
        }
        return out.toString();
    }

    private String assessmentBlock(Published published) {
        ReviewAssessment assessment = published.record().getAssessment();
        if (assessment == null) {
            return "Assessment " + published.output().getReference() + "-A: not recorded.\n";
        }
        StringBuilder out = new StringBuilder();
        out.append("Assessment ").append(published.output().getReference()).append("-A · ")
                .append(assessment.getConclusion()).append('\n');
        out.append("Summary: ").append(field(assessment.getSummary())).append('\n');
        if (assessment.getReviewedAreas() != null && !assessment.getReviewedAreas().isBlank()) {
            out.append("Reviewed: ").append(field(assessment.getReviewedAreas()))
                    .append('\n');
        }
        if (assessment.getLimitations() != null && !assessment.getLimitations().isBlank()) {
            out.append("Not verified: ").append(field(assessment.getLimitations()))
                    .append('\n');
        }
        return out.toString();
    }

    private String findingBlock(ReviewFinding finding, boolean detailed) {
        StringBuilder out = new StringBuilder();
        out.append(finding.getReference()).append(" · ")
                .append(finding.getSeverity()).append(" · ")
                .append(TextSupport.collapseWhitespace(finding.getTitle())).append('\n');
        if (detailed) {
            out.append("Why: ").append(field(finding.getExplanation())).append('\n');
            out.append("Impact: ").append(field(finding.getImpact())).append('\n');
            out.append("Recommendation: ").append(field(finding.getRecommendation()))
                    .append('\n');
            for (ReviewFindingLocation location : finding.getLocations()) {
                out.append("At: ").append(describeLocation(location)).append(" · ")
                        .append(field(location.getDescription())).append('\n');
            }
            if (finding.getSuggestion() != null) {
                CodeSuggestion suggestion = finding.getSuggestion().toModel();
                out.append("Suggested change: ").append(suggestion.path()).append(':')
                        .append(suggestion.startLine()).append('-').append(suggestion.endLine()).append('\n')
                        .append(TextSupport.abbreviate(suggestion.toDiff(), MAX_FIELD_CHARS)).append('\n');
            }
        } else {
            out.append("  ").append(field(finding.getExplanation())).append('\n');
        }
        return out.toString();
    }

    private static boolean matches(ReviewFinding finding, String needle) {
        return contains(finding.getTitle(), needle) || contains(finding.getExplanation(), needle)
                || contains(finding.getCategory(), needle)
                || finding.getLocations().stream()
                        .anyMatch(location -> contains(location.getPath(), needle));
    }

    private static boolean contains(String value, String needle) {
        return value != null && value.toLowerCase(Locale.ROOT).contains(needle);
    }

    private static String conclusionOf(Published published) {
        ReviewAssessment assessment = published.record().getAssessment();
        return assessment == null ? "FINALIZED" : assessment.getConclusion().name();
    }

    private static String countsOf(Published published) {
        List<ReviewFinding> findings = published.activeFindings();
        long blocker = findings.stream().filter(f -> f.getSeverity() == ReviewSeverity.BLOCKER).count();
        long medium = findings.stream().filter(f -> f.getSeverity() == ReviewSeverity.MEDIUM).count();
        long low = findings.stream().filter(f -> f.getSeverity() == ReviewSeverity.LOW).count();
        return blocker + " blocker, " + medium + " medium, " + low + " low";
    }

    private static String describeLocation(ReviewFindingLocation location) {
        StringBuilder text = new StringBuilder(location.getPath());
        if (location.getStartLine() != null) {
            text.append(':').append(location.getStartLine());
            if (location.getEndLine() != null && !location.getEndLine().equals(location.getStartLine())) {
                text.append('-').append(location.getEndLine());
            }
        }
        return text.append(" (").append(location.getSide()).append(')').toString();
    }

    /** A free-text field on one line, cut to {@link #MAX_FIELD_CHARS}. */
    private static String field(String value) {
        return TextSupport.abbreviate(TextSupport.collapseWhitespace(value), MAX_FIELD_CHARS);
    }

    private static String bound(StringBuilder out) {
        String text = out.toString();
        if (text.length() <= MAX_TEXT_CHARS) {
            return text.stripTrailing();
        }
        return TextSupport.truncate(text, MAX_TEXT_CHARS,
                "\n… (result truncated; ask for a narrower reference or query)");
    }

    /** Parsed form of a user-supplied reference: {@code O12}, {@code O12-F3}, {@code O12-A}. */
    record FeedbackTargetView(Kind kind, String outputReference, int ordinal) {

        enum Kind { REVIEW, FINDING, ASSESSMENT }

        static Optional<FeedbackTargetView> parse(String raw) {
            if (raw == null || raw.isBlank()) {
                return Optional.empty();
            }
            String trimmed = raw.trim().toUpperCase(Locale.ROOT);
            boolean assessment = trimmed.endsWith("-A");
            String withoutSuffix = assessment ? trimmed.substring(0, trimmed.length() - 2) : trimmed;
            int f = withoutSuffix.lastIndexOf("-F");
            if (f > 0) {
                try {
                    int ordinal = Integer.parseInt(withoutSuffix.substring(f + 2));
                    return Optional.of(new FeedbackTargetView(Kind.FINDING,
                            withoutSuffix.substring(0, f), ordinal));
                } catch (NumberFormatException e) {
                    return Optional.empty();
                }
            }
            if (!withoutSuffix.matches("O[1-9][0-9]*")) {
                return Optional.empty();
            }
            return Optional.of(new FeedbackTargetView(
                    assessment ? Kind.ASSESSMENT : Kind.REVIEW, withoutSuffix, 0));
        }
    }
}
