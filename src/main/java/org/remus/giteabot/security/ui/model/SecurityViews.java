package org.remus.giteabot.security.ui.model;

import org.remus.giteabot.reviewui.ReviewUiViews.PageOf;
import org.remus.giteabot.security.model.ImpactClassification;
import org.remus.giteabot.security.model.ImpactDecider;
import org.remus.giteabot.security.model.ScanStatus;
import org.remus.giteabot.security.model.VulnerabilitySeverity;

import java.util.List;
import java.util.Map;

/** What the tabs of the Security page render. Times are pre-formatted in UTC. */
public final class SecurityViews {

    private SecurityViews() {
    }

    /** Findings by severity; {@code total} also counts findings without a severity. */
    public record Figures(int critical, int high, int medium, int low, int total) {

        public static Figures of(SecurityFacts.SeverityCounts counts) {
            return new Figures(counts.critical(), counts.high(), counts.medium(), counts.low(), counts.total());
        }
    }

    /** A pull request as the tables show it: number, browser link (or {@code null}) and state. */
    public record PrLink(Long number, String url, SecurityFacts.PrState state) {
    }

    /** A source location: the text and a browser link to the file at the scanned commit (or {@code null}). */
    public record Location(String path, String url) {
    }

    /** The Overview tab. */
    public record OverviewView(Figures latest, int distinctVulnerabilities, int branches, int commits, int scans,
                               int repositories, int affected, int mitigated, int needsReview, int notAnalysed,
                               int notAffected, List<TopVulnerability> top, boolean singleBranch,
                               Map<String, Object> charts) {
    }

    /** A critical or high vulnerability of the Overview, by the number of branches whose latest commit has it. */
    public record TopVulnerability(String primaryId, VulnerabilitySeverity severity, String packageLabel,
                                   String version, String fixedIn, int branches) {
    }

    /** One branch: its latest scanned commit and how that compares with the commit scanned before it. */
    public record BranchRow(String project, String branch, PrLink pr, String commit, Boolean commitMatches,
                            Figures figures, Integer delta, int commits, String lastScan, String tool,
                            String commitsQuery) {
    }

    /** One uploaded report. */
    public record CommitRow(String scannedAt, String project, String branch, String commit, Boolean commitMatches,
                            PrLink pr, Figures figures, int affected, int mitigated, int needsReview,
                            String tool, ScanStatus status, String outputReference, String runsQuery,
                            boolean superseded) {
    }

    /** A vulnerability at one location in the branches' latest commits. */
    public record VulnerabilityRow(String primaryId, List<String> aliases, VulnerabilitySeverity severity,
                                   String packageLabel, String version, String fixedIn, Location location,
                                   int branches, int affected, int mitigated) {
    }

    public record BranchesView(PageOf<BranchRow> rows) {
    }

    public record CommitsView(PageOf<CommitRow> rows) {
    }

    public record VulnerabilitiesView(PageOf<VulnerabilityRow> rows) {
    }

    /** A branch whose latest scanned commit has the vulnerability. */
    public record PresenceRow(String project, String branch, PrLink pr, String commit, String packageLabel,
                              String version, Location location, int commitsWithIt, int commitsScanned) {
    }

    /** A scan that reported the vulnerability. */
    public record ScanHitRow(String scannedAt, String project, String branch, String commit, String version,
                             String location) {
    }

    /** An AI verdict on the vulnerability. */
    public record VerdictRow(String reference, ImpactClassification classification, ImpactDecider decidedBy,
                             String project, PrLink pr, String branch, String commit, String createdAt,
                             String reasoning, List<Location> evidence) {
    }

    /** The vulnerability detail page; {@code found} is false for an unknown ID. */
    public record DetailView(boolean found, String primaryId, String title, VulnerabilitySeverity severity,
                             String cvss, String cvssVector, String published, String firstSeen, String lastSeen,
                             List<String> aliases, List<String> references, List<PresenceRow> presence,
                             List<ScanHitRow> scans, boolean scansCut, List<VerdictRow> verdicts) {
    }
}
