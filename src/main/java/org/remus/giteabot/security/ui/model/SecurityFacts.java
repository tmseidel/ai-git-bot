package org.remus.giteabot.security.ui.model;

import org.remus.giteabot.security.model.ImpactClassification;
import org.remus.giteabot.security.model.ImpactDecider;
import org.remus.giteabot.security.model.ScanStatus;
import org.remus.giteabot.security.model.VulnerabilitySeverity;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The rows the Security page reads, as the loader returns them. Owner and repository keep the case
 * the provider reported (for display and links); the keys compare them in lower case.
 */
public final class SecurityFacts {

    private SecurityFacts() {
    }

    /** Whether a pull request is open, merged or closed; a pull request without a recorded outcome is open. */
    public enum PrState {
        OPEN,
        MERGED,
        CLOSED
    }

    /** A pull request of one Git integration. */
    public record PrKey(Long gitIntegrationId, String owner, String repo, Long number) {

        public static PrKey of(Long gitIntegrationId, String owner, String repo, Long number) {
            return new PrKey(gitIntegrationId, lower(owner), lower(repo), number);
        }
    }

    /** A head branch of one repository: the grouping key of the statistics. */
    public record BranchKey(Long gitIntegrationId, String owner, String repo, String branch) {

        public static BranchKey of(Long gitIntegrationId, String owner, String repo, String branch) {
            return new BranchKey(gitIntegrationId, lower(owner), lower(repo), branch == null ? "" : branch);
        }
    }

    /** One uploaded report. */
    public record ScanFact(long id, Long gitIntegrationId, Long botId, String owner, String repo, Long prNumber,
                           Long outputId, String outputReference, String branch, String commitSha,
                           Boolean commitMatches, String toolName, String toolVersion, ScanStatus status,
                           Instant receivedAt) {

        public BranchKey branchKey() {
            return BranchKey.of(gitIntegrationId, owner, repo, branch);
        }

        public PrKey prKey() {
            return PrKey.of(gitIntegrationId, owner, repo, prNumber);
        }

        /** The commit a figure belongs to: repository and commit, case-insensitive. */
        public String commitKey() {
            return gitIntegrationId + "/" + lower(owner) + "/" + lower(repo) + "@"
                    + (commitSha == null ? "#" + id : commitSha.toLowerCase(Locale.ROOT));
        }

        public String project() {
            return owner + "/" + repo;
        }
    }

    /** Findings of one scan by severity. */
    public record SeverityCounts(int critical, int high, int medium, int low, int unknown) {

        public static final SeverityCounts NONE = new SeverityCounts(0, 0, 0, 0, 0);

        public SeverityCounts plus(VulnerabilitySeverity severity, int count) {
            return switch (severity == null ? VulnerabilitySeverity.UNKNOWN : severity) {
                case CRITICAL -> new SeverityCounts(critical + count, high, medium, low, unknown);
                case HIGH -> new SeverityCounts(critical, high + count, medium, low, unknown);
                case MEDIUM -> new SeverityCounts(critical, high, medium + count, low, unknown);
                case LOW -> new SeverityCounts(critical, high, medium, low + count, unknown);
                case UNKNOWN -> new SeverityCounts(critical, high, medium, low, unknown + count);
            };
        }

        public int total() {
            return critical + high + medium + low + unknown;
        }
    }

    /** One finding of a scan, with its catalogue entry. */
    public record OccurrenceFact(long scanId, long vulnerabilityId, String primaryId, String aliasesJson,
                                 VulnerabilitySeverity severity, String ecosystem, String packageNamespace,
                                 String packageName, String installedVersion, String fixedVersionsJson,
                                 String manifestPath) {

        public String packageLabel() {
            return packageNamespace == null || packageNamespace.isBlank() ? packageName
                    : packageNamespace + ":" + packageName;
        }
    }

    /** One AI verdict of a cve-impact output, with where its pull request and scan were. */
    public record VerdictFact(long entryId, long outputId, String outputReference, int ordinal, long vulnerabilityId,
                              String primaryId, ImpactClassification classification, ImpactDecider decidedBy,
                              String reasoning, String evidenceJson, Instant createdAt, Long gitIntegrationId,
                              Long botId, String owner, String repo, Long prNumber, String branch,
                              String commitSha) {

        public String reference() {
            return outputReference + "-V" + ordinal;
        }

        public PrKey prKey() {
            return PrKey.of(gitIntegrationId, owner, repo, prNumber);
        }

        public BranchKey branchKey() {
            return branch == null ? null : BranchKey.of(gitIntegrationId, owner, repo, branch);
        }
    }

    /** The scans of the period with their figures, the pull requests' states and the verdicts of the period. */
    public record Dataset(List<ScanFact> scans, Map<Long, SeverityCounts> counts, Map<PrKey, PrState> prStates,
                          List<VerdictFact> verdicts) {
    }

    private static String lower(String value) {
        return value == null ? null : value.toLowerCase(Locale.ROOT);
    }
}
