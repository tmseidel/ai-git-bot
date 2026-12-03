package org.remus.giteabot.security.report;

import org.remus.giteabot.security.model.ParsedScanReport;
import org.remus.giteabot.security.model.ReportFormat;
import org.remus.giteabot.security.model.ScanParseOptions;
import tools.jackson.databind.JsonNode;

/**
 * SPI of one scan-report format. Implementations are Spring beans collected by
 * {@link ScanReportParsers}, which detects the format from the document's root keys.
 */
public interface ScanReportParser {

    ReportFormat format();

    /** Whether the parsed document's root looks like this format. */
    boolean accepts(JsonNode root);

    /**
     * Reads the findings. Malformed findings are skipped and counted, never fatal; a document
     * that does not have the format's basic shape throws {@link ScanReportException}.
     */
    ParsedScanReport parse(JsonNode root, ScanParseOptions options);
}
