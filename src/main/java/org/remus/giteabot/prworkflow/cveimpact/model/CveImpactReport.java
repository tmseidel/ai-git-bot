package org.remus.giteabot.prworkflow.cveimpact.model;

import org.remus.giteabot.security.model.VulnerabilitySeverity;

import java.util.List;
import java.util.Map;

/**
 * A stored {@code cve-impact} output, ready to render: the comment is built from this and nothing
 * else.
 *
 * @param outputReference   the output's public reference ({@code O1234})
 * @param prNumber          pull request
 * @param scan              the head scan
 * @param figures           findings of the head scan by reported severity (absolute figures)
 * @param rows              every stored verdict, by ordinal
 * @param previousReference the reference of the previous output for this PR; may be {@code null}
 */
public record CveImpactReport(String outputReference,
                              long prNumber,
                              CveImpactScanInfo scan,
                              Map<VulnerabilitySeverity, Integer> figures,
                              List<CveImpactRow> rows,
                              String previousReference) {

    public CveImpactReport {
        figures = figures == null ? Map.of() : Map.copyOf(figures);
        rows = rows == null ? List.of() : List.copyOf(rows);
    }

    /** Total findings of the head scan. */
    public int totalFindings() {
        return figures.values().stream().mapToInt(Integer::intValue).sum();
    }
}
