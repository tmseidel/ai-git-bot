package org.remus.giteabot.prworkflow.cveimpact;

import org.remus.giteabot.prworkflow.cveimpact.model.CveImpactReport;
import org.remus.giteabot.prworkflow.cveimpact.model.CveImpactRow;
import org.remus.giteabot.prworkflow.cveimpact.model.CveImpactScanInfo;
import org.remus.giteabot.security.model.ImpactClassification;
import org.remus.giteabot.security.model.ScanStatus;
import org.remus.giteabot.security.model.VulnerabilitySeverity;
import org.remus.giteabot.util.TextSupport;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * Renders the Markdown PR comments of the {@code cve-impact} workflow. The result comment is built
 * from a stored {@link CveImpactReport} only — never from model output or the raw report.
 *
 * <p>Everything that came from a report (IDs, titles, package names, versions, paths) is escaped:
 * table and emphasis characters, HTML, and {@code @} (which would mention users). Only
 * {@code http(s)} URLs — already filtered on import — become links.</p>
 */
public final class CveImpactSummaryRenderer {

    static final String HEADER = "## 🛡️ CVE impact";

    private static final int MAX_TITLE_CHARS = 120;

    private CveImpactSummaryRenderer() {
    }

    public static String renderSkipped(long prNumber, String reason) {
        return HEADER + "\n\nSkipped for **PR #" + prNumber + "** — " + reason + "\n";
    }

    public static String renderFailed(long prNumber, String reason) {
        return HEADER + "\n\n❌ The vulnerability comparison for **PR #" + prNumber + "** could not be completed: "
                + reason + "\n";
    }

    /** Whether the report contains anything besides unchanged findings. */
    public static boolean hasChanges(CveImpactReport report) {
        return report.rows().stream().anyMatch(r -> r.classification() != ImpactClassification.UNCHANGED);
    }

    /**
     * The result comment.
     *
     * @param minSeverity rows below it are counted, not listed
     */
    public static String renderReport(CveImpactReport report, VulnerabilitySeverity minSeverity) {
        StringBuilder sb = new StringBuilder(HEADER).append("\n\n");
        sb.append("**PR #").append(report.prNumber()).append("**");
        String tool = toolLabel(report.head() != null ? report.head() : report.base());
        if (tool != null) {
            sb.append(" · ").append(tool);
        }
        sb.append(" · base ").append(commitLabel(report.base()))
                .append(" · head ").append(commitLabel(report.head()))
                .append(" · `").append(report.outputReference()).append("`\n");

        List<String> warnings = warnings(report);
        if (!warnings.isEmpty()) {
            sb.append('\n');
            for (String warning : warnings) {
                sb.append("> ⚠️ ").append(warning).append('\n');
            }
        }

        int hidden = 0;
        boolean listed = false;
        for (Section section : Section.values()) {
            List<CveImpactRow> rows = new ArrayList<>();
            for (CveImpactRow row : report.rows()) {
                if (section.covers(row.classification())) {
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
            listed = true;
            sb.append("\n### ").append(section.title).append(" (").append(rows.size()).append(")\n\n");
            sb.append("| Ref | Vulnerability | Severity | Package | Version | Location |");
            sb.append(section == Section.FIXED ? " How |\n|---|---|---|---|---|---|---|\n" : "\n|---|---|---|---|---|---|\n");
            for (CveImpactRow row : rows) {
                sb.append("| `").append(code(row.reference())).append("` | ")
                        .append(vulnerabilityCell(row)).append(" | ")
                        .append(severityOf(row).name()).append(" | ")
                        .append('`').append(code(row.packageName())).append("` | ")
                        .append(versionCell(row)).append(" | ")
                        .append('`').append(code(row.manifestPath())).append("` |");
                if (section == Section.FIXED) {
                    sb.append(' ').append(row.classification() == ImpactClassification.FIXED_BY_REMOVAL
                            ? "removal" : row.classification() == ImpactClassification.MITIGATED_IN_CODE
                            ? "code" : "upgrade").append(" |");
                }
                sb.append('\n');
            }
        }

        long unchanged = report.rows().stream()
                .filter(r -> r.classification() == ImpactClassification.UNCHANGED).count();
        if (!listed && unchanged == 0 && hidden == 0) {
            sb.append("\nNo known vulnerabilities in base or head.\n");
        } else if (!listed && hidden == 0) {
            sb.append("\nThis pull request does not change which known vulnerabilities affect the software.\n");
        }
        if (unchanged > 0) {
            sb.append("\n<details><summary>Unchanged: ").append(unchanged)
                    .append(unchanged == 1 ? " finding" : " findings")
                    .append(" present in base and head</summary>\n\n")
                    .append("These were already present before this pull request and are not affected by it.\n")
                    .append("</details>\n");
        }
        if (hidden > 0) {
            sb.append("\n_").append(hidden).append(hidden == 1 ? " change" : " changes")
                    .append(" below the minimum severity (").append(minSeverity.name())
                    .append(") ").append(hidden == 1 ? "is" : "are").append(" not listed._\n");
        }
        if (report.previousReference() != null) {
            sb.append("\n_Supersedes the previous result `").append(code(report.previousReference())).append("`._\n");
        }
        return sb.toString();
    }

    private enum Section {
        INTRODUCED("Introduced by this PR", ImpactClassification.INTRODUCED_BY_DEPENDENCY),
        NEWLY_REACHABLE("Newly reachable", ImpactClassification.NEWLY_REACHABLE),
        STILL_AFFECTED("Still affected", ImpactClassification.STILL_AFFECTED),
        FIXED("Fixed by this PR", ImpactClassification.FIXED_BY_UPGRADE, ImpactClassification.FIXED_BY_REMOVAL,
                ImpactClassification.MITIGATED_IN_CODE),
        NEEDS_REVIEW("Needs review", ImpactClassification.NEEDS_HUMAN);

        private final String title;
        private final List<ImpactClassification> classes;

        Section(String title, ImpactClassification... classes) {
            this.title = title;
            this.classes = List.of(classes);
        }

        boolean covers(ImpactClassification classification) {
            return classes.contains(classification);
        }
    }

    private static List<String> warnings(CveImpactReport report) {
        List<String> warnings = new ArrayList<>();
        CveImpactScanInfo base = report.base();
        CveImpactScanInfo head = report.head();
        if (base != null && head != null && (!Objects.equals(lower(base.toolName()), lower(head.toolName()))
                || !Objects.equals(base.toolVersion(), head.toolVersion()))) {
            warnings.add("Base and head were scanned with different tools (" + escape(toolLabel(base)) + " vs. "
                    + escape(toolLabel(head)) + "); differences may come from the scanners, not the pull request.");
        }
        for (CveImpactScanInfo scan : new CveImpactScanInfo[]{base, head}) {
            if (scan == null) {
                continue;
            }
            String role = scan == base ? "base" : "head";
            if (Boolean.FALSE.equals(scan.commitMatches())) {
                warnings.add("The " + role + " report names a different commit than `" + shortSha(scan.commitSha())
                        + "`; it may not describe this pull request.");
            }
            if (scan.status() == ScanStatus.PARTIAL) {
                warnings.add("The " + role + " report had more findings than the import limit; only the first "
                        + scan.findingCount() + " were compared.");
            }
            if (scan.skippedCount() > 0) {
                warnings.add(scan.skippedCount() + " malformed finding(s) of the " + role + " report were skipped.");
            }
        }
        return warnings;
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

    private static String versionCell(CveImpactRow row) {
        String base = row.baseVersion();
        String head = row.headVersion();
        String text;
        if (base != null && head != null) {
            text = base.equals(head) ? code(base) + " (unchanged)" : code(base) + " → " + code(head);
        } else if (base != null) {
            text = code(base) + switch (row.classification()) {
                case FIXED_BY_REMOVAL -> " → removed";
                case FIXED_BY_UPGRADE -> row.fixedVersions().isEmpty() ? " → not affected"
                        : " → not affected (fixed in " + code(String.join(", ", row.fixedVersions())) + ")";
                default -> "";
            };
        } else if (head != null) {
            text = "→ " + code(head) + (row.fixedVersions().isEmpty() ? ""
                    : " (fixed in " + code(String.join(", ", row.fixedVersions())) + ")");
        } else {
            text = "?";
        }
        return "`" + text.replace("`", "") + "`";
    }

    private static String toolLabel(CveImpactScanInfo scan) {
        if (scan == null || scan.toolName() == null) {
            return null;
        }
        return code(scan.toolName()) + (scan.toolVersion() == null ? "" : " " + code(scan.toolVersion()));
    }

    private static String commitLabel(CveImpactScanInfo scan) {
        if (scan == null) {
            return "(no scan)";
        }
        String mark = scan.commitMatches() == null ? "" : scan.commitMatches() ? " ✓" : " ✗";
        return "`" + shortSha(scan.commitSha()) + "`" + mark;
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

    private static String lower(String value) {
        return value == null ? null : value.toLowerCase(Locale.ROOT);
    }
}
