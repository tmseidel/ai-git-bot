package org.remus.giteabot.prworkflow.cveimpact.model;

import java.util.List;

/**
 * A stored {@code cve-impact} output, ready to render: the comment is built from this and nothing
 * else.
 *
 * @param outputReference   the output's public reference ({@code O1234})
 * @param prNumber          pull request
 * @param base              the base scan
 * @param head              the head scan
 * @param rows              every stored entry, by ordinal
 * @param previousReference the reference of the previous output for this PR; may be {@code null}
 */
public record CveImpactReport(String outputReference,
                              long prNumber,
                              CveImpactScanInfo base,
                              CveImpactScanInfo head,
                              List<CveImpactRow> rows,
                              String previousReference) {

    public CveImpactReport {
        rows = rows == null ? List.of() : List.copyOf(rows);
    }
}
