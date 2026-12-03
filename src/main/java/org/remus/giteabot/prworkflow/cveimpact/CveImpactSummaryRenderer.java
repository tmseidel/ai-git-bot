package org.remus.giteabot.prworkflow.cveimpact;

import org.remus.giteabot.prworkflow.cveimpact.model.CveImpactReport;
import org.remus.giteabot.prworkflow.cveimpact.model.CveImpactRow;
import org.remus.giteabot.prworkflow.cveimpact.model.CveImpactScanInfo;
import org.remus.giteabot.prworkflow.cveimpact.model.FormalDecision;
import org.remus.giteabot.security.model.ImpactClassification;
import org.remus.giteabot.security.model.ImpactDecider;
import org.remus.giteabot.security.model.ScanStatus;
import org.remus.giteabot.security.model.VulnerabilitySeverity;
import org.remus.giteabot.util.TextSupport;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;

/**
 * Renders the Markdown PR comments of the {@code cve-impact} workflow. The result comment is built
 * from a stored {@link CveImpactReport} only — never from model output or the raw report.
 *
 * <p>Everything that came from a report (IDs, titles, package names, versions, paths) is escaped:
 * table and emphasis characters, HTML, and {@code @} (which would mention users). Only
 * {@code http(s)} URLs — already filtered on import — become links. Model reasoning is escaped the
 * same way.</p>
 */
public final class CveImpactSummaryRenderer {

    static final String HEADER = "## 🛡️ CVE impact";

    private static final int MAX_TITLE_CHARS = 120;
    private static final int MAX_REASONING_CHARS = 400;

    private CveImpactSummaryRenderer() {
    }

    public static String renderSkipped(long prNumber, String reason) {
        return HEADER + "\n\nSkipped for **PR #" + prNumber + "** — " + reason + "\n";
    }

    public static String renderFailed(long prNumber, String reason) {
        return HEADER + "\n\n❌ The vulnerability check for **PR #" + prNumber + "** could not be completed: "
                + reason + "\n";
    }

    /** The line that explains a formal review action (R4); empty for {@code NONE}. */
    public static String renderDecision(FormalDecision decision) {
        String threshold = decision.minSeverity() == null ? "any severity"
                : decision.minSeverity().name().toLowerCase(Locale.ROOT);
        return switch (decision.action()) {
            case REQUEST_CHANGES -> "\n**Changes requested:** " + decision.blocking().size()
                    + (decision.blocking().size() == 1 ? " finding" : " findings") + " at or above *" + threshold
                    + "* " + (decision.blocking().size() == 1 ? "is" : "are") + " affected by this change ("
                    + decision.blocking().stream().map(ref -> "`" + escape(ref) + "`")
                    .collect(Collectors.joining(", ")) + ").\n";
            case APPROVE -> "\n**Change request lifted:** no finding at or above *" + threshold
                    + "* is affected by this change any more. This approval only lifts the earlier vulnerability "
                    + "check; it is not a review of the pull request.\n";
            case NONE -> "";
        };
    }

    /** Whether a verdict needs the reader: affected, mitigated, left for review, or not assessed. */
    public static boolean needsAttention(CveImpactReport report) {
        return report.rows().stream().anyMatch(r -> r.classification() != ImpactClassification.NOT_AFFECTED);
    }

    /**
     * The result comment: the head commit's absolute figures, then the verdicts.
     *
     * @param minSeverity verdicts below it are counted, not listed
     */
    public static String renderReport(CveImpactReport report, VulnerabilitySeverity minSeverity) {
        StringBuilder sb = new StringBuilder(HEADER).append("\n\n");
        sb.append("**PR #").append(report.prNumber()).append("**");
        String tool = toolLabel(report.scan());
        if (tool != null) {
            sb.append(" · ").append(tool);
        }
        sb.append(" · ").append(commitLabel(report.scan()))
                .append(" · `").append(report.outputReference()).append("`\n\n");
        sb.append(figuresLine(report)).append('\n');

        List<String> warnings = warnings(report.scan());
        if (!warnings.isEmpty()) {
            sb.append('\n');
            for (String warning : warnings) {
                sb.append("> ⚠️ ").append(warning).append('\n');
            }
        }

        int hidden = 0;
        for (Section section : Section.values()) {
            List<CveImpactRow> rows = new ArrayList<>();
            for (CveImpactRow row : report.rows()) {
                if (row.classification() == section.classification) {
                    if (severityOf(row).isAtLeast(minSeverity)) {
                        rows.add(row);
                    } else {
                        hidden++;
                    }
                }
            }
            if (rows.isEmpty()) {
                continue;
            }
            sb.append("\n### ").append(section.title).append(" (").append(rows.size()).append(")\n\n");
            sb.append("| Ref | Vulnerability | Severity | Package | Version | Location |\n");
            sb.append("|---|---|---|---|---|---|\n");
            for (CveImpactRow row : rows) {
                sb.append("| `").append(code(row.reference())).append("` | ")
                        .append(vulnerabilityCell(row)).append(" | ")
                        .append(severityOf(row).name()).append(" | ")
                        .append('`').append(code(row.packageName())).append("` | ")
                        .append(versionCell(row)).append(" | ")
                        .append('`').append(code(row.manifestPath())).append("` |\n");
            }
            appendExplanations(sb, rows);
        }

        long notAffected = report.rows().stream()
                .filter(r -> r.classification() == ImpactClassification.NOT_AFFECTED).count();
        long notAnalysed = report.rows().stream()
                .filter(r -> r.classification() == ImpactClassification.NOT_ANALYSED).count();
        if (report.rows().isEmpty()) {
            sb.append(report.totalFindings() == 0 ? "\nNo known vulnerabilities in this commit.\n"
                    : "\nThe pull request changes no source or manifest file of an affected ecosystem, so no"
                    + " finding was assessed against the change.\n");
        }
        if (notAffected > 0) {
            sb.append("\n_Not affected by this change: ").append(notAffected)
                    .append(notAffected == 1 ? " assessed finding" : " assessed findings").append("._\n");
        }
        if (notAnalysed > 0) {
            sb.append("\n_").append(notAnalysed).append(notAnalysed == 1 ? " further finding" : " further findings")
                    .append(" related to the change ").append(notAnalysed == 1 ? "was" : "were")
                    .append(" not assessed: the AI limit (`maxAiFindings`) was reached._\n");
        }
        if (hidden > 0) {
            sb.append("\n_").append(hidden).append(hidden == 1 ? " verdict" : " verdicts")
                    .append(" below the minimum severity (").append(minSeverity.name())
                    .append(") ").append(hidden == 1 ? "is" : "are").append(" not listed._\n");
        }
        if (report.previousReference() != null) {
            sb.append("\n_Supersedes the previous result `").append(code(report.previousReference())).append("`._\n");
        }
        return sb.toString();
    }

    /** {@code Vulnerabilities in this commit: 67 findings (critical 2 · high 21 · ...)}. */
    private static String figuresLine(CveImpactReport report) {
        int total = report.totalFindings();
        StringBuilder sb = new StringBuilder("Vulnerabilities in this commit: **").append(total).append("** ")
                .append(total == 1 ? "finding" : "findings");
        List<String> parts = new ArrayList<>();
        for (VulnerabilitySeverity severity : VulnerabilitySeverity.values()) {
            Integer count = report.figures().get(severity);
            if (count != null && count > 0) {
                parts.add(severity.name().toLowerCase(Locale.ROOT) + " " + count);
            }
        }
        if (!parts.isEmpty()) {
            sb.append(" (").append(String.join(" · ", parts)).append(')');
        }
        return sb.toString();
    }

    /**
     * Below a table: why the AI (or the workflow) decided — the reasoning, escaped like report text,
     * and the verified evidence locations.
     */
    private static void appendExplanations(StringBuilder sb, List<CveImpactRow> rows) {
        List<CveImpactRow> explained = rows.stream()
                .filter(r -> r.reasoning() != null && !r.reasoning().isBlank())
                .toList();
        if (explained.isEmpty()) {
            return;
        }
        sb.append('\n');
        for (CveImpactRow row : explained) {
            sb.append("- `").append(code(row.reference())).append("`")
                    .append(row.decidedBy() == ImpactDecider.AI ? " (AI): " : ": ")
                    .append(escape(TextSupport.abbreviate(TextSupport.collapseWhitespace(row.reasoning()),
                            MAX_REASONING_CHARS)));
            if (!row.evidence().isEmpty()) {
                sb.append(" — ").append(String.join(", ", row.evidence().stream()
                        .map(e -> "`" + code(e.label()) + "`").toList()));
            }
            sb.append('\n');
        }
    }

    private enum Section {
        AFFECTED("Affected by this change", ImpactClassification.AFFECTED_BY_CHANGE),
        MITIGATED("Mitigated by this change", ImpactClassification.MITIGATED_BY_CHANGE),
        NEEDS_REVIEW("Needs review", ImpactClassification.NEEDS_HUMAN);

        private final String title;
        private final ImpactClassification classification;

        Section(String title, ImpactClassification classification) {
            this.title = title;
            this.classification = classification;
        }
    }

    private static List<String> warnings(CveImpactScanInfo scan) {
        List<String> warnings = new ArrayList<>();
        if (scan == null) {
            return warnings;
        }
        if (Boolean.FALSE.equals(scan.commitMatches())) {
            warnings.add("The report names a different commit than `" + shortSha(scan.commitSha())
                    + "`; it may not describe this pull request.");
        }
        if (scan.status() == ScanStatus.PARTIAL) {
            warnings.add("The report had more findings than the import limit; only the first "
                    + scan.findingCount() + " were imported.");
        }
        if (scan.skippedCount() > 0) {
            warnings.add(scan.skippedCount() + " malformed finding(s) of the report were skipped.");
        }
        return warnings;
    }

    private static String versionCell(CveImpactRow row) {
        String text = row.version() == null ? "?" : code(row.version());
        if (!row.fixedVersions().isEmpty()) {
            text += " (fixed in " + code(String.join(", ", row.fixedVersions())) + ")";
        }
        return "`" + text.replace("`", "") + "`";
    }

    private static String commitLabel(CveImpactScanInfo scan) {
        if (scan == null) {
            return "(no scan)";
        }
        String mark = scan.commitMatches() == null ? "" : scan.commitMatches() ? " ✓" : " ✗";
        String branch = scan.branch() == null || scan.branch().isBlank() ? "" : "`" + code(scan.branch()) + "` @ ";
        return branch + "`" + shortSha(scan.commitSha()) + "`" + mark;
    }

    private static VulnerabilitySeverity severityOf(CveImpactRow row) {
        return row.severity() == null ? VulnerabilitySeverity.UNKNOWN : row.severity();
    }

    private static String vulnerabilityCell(CveImpactRow row) {
        String id = escape(row.vulnerabilityId());
        String cell = row.referenceUrl() == null ? id : "[" + id + "](" + linkTarget(row.referenceUrl()) + ")";
        if (row.title() != null && !row.title().isBlank()) {
            cell += "<br/>" + escape(TextSupport.abbreviate(TextSupport.collapseWhitespace(row.title()), MAX_TITLE_CHARS));
        }
        return cell;
    }

    private static String toolLabel(CveImpactScanInfo scan) {
        if (scan == null || scan.toolName() == null) {
            return null;
        }
        return code(scan.toolName()) + (scan.toolVersion() == null ? "" : " " + code(scan.toolVersion()));
    }

    private static String shortSha(String sha) {
        if (sha == null) {
            return "?";
        }
        String clean = code(sha);
        return clean.length() > 7 ? clean.substring(0, 7) : clean;
    }

    /** Text for a code span: backticks and line breaks removed. */
    static String code(String value) {
        if (value == null) {
            return "";
        }
        return value.replace("`", "'").replace("|", "\\|").replaceAll("[\\r\\n]+", " ");
    }

    /** Escapes report text for a Markdown table cell outside code spans. */
    static String escape(String value) {
        if (value == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder(value.length() + 16);
        for (char c : value.replaceAll("[\\r\\n]+", " ").toCharArray()) {
            switch (c) {
                case '<' -> sb.append("&lt;");
                case '>' -> sb.append("&gt;");
                case '&' -> sb.append("&amp;");
                case '@' -> sb.append("&#64;");
                case '|', '`', '*', '_', '[', ']', '(', ')', '#', '!', '~', '\\' -> sb.append('\\').append(c);
                default -> sb.append(c);
            }
        }
        return sb.toString();
    }

    private static String linkTarget(String url) {
        return url.replace(" ", "%20").replace("(", "%28").replace(")", "%29").replace("<", "%3C")
                .replace(">", "%3E");
    }
}
