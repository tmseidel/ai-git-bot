package org.remus.giteabot.security.model;

/**
 * Limits and hints for parsing one report.
 *
 * @param maxFindings findings imported at most; the rest makes the scan {@link ScanStatus#PARTIAL}
 * @param basePath    directory the scanner ran in (e.g. {@code /tmp/head}); stripped from absolute
 *                    manifest paths so base and head locations compare equal. {@code null} lets
 *                    the parser strip the common directory of all absolute paths in the report.
 */
public record ScanParseOptions(int maxFindings, String basePath) {

    /** Default cap on imported findings per report. */
    public static final int DEFAULT_MAX_FINDINGS = 5_000;

    public static ScanParseOptions defaults() {
        return new ScanParseOptions(DEFAULT_MAX_FINDINGS, null);
    }
}
