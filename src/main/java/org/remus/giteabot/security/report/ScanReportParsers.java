package org.remus.giteabot.security.report;

import org.remus.giteabot.security.model.ParsedScanReport;
import org.remus.giteabot.security.model.ReportFormat;
import org.remus.giteabot.security.model.ScanParseOptions;
import org.remus.giteabot.util.TextSupport;
import org.springframework.stereotype.Component;
import tools.jackson.core.StreamReadConstraints;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.util.Comparator;
import java.util.List;

/**
 * Detects the format of an uploaded report from its root keys and hands it to the matching
 * {@link ScanReportParser}. The body is untrusted: callers bound its size before it gets here, and
 * Jackson additionally caps nesting depth and the length of single strings, so a hostile document
 * cannot exhaust the parser.
 */
@Component
public class ScanReportParsers {

    static final int MAX_NESTING_DEPTH = 64;
    static final int MAX_STRING_LENGTH = 1_000_000;

    private static final ObjectMapper MAPPER = JsonMapper.builder(JsonFactory.builder()
                    .streamReadConstraints(StreamReadConstraints.builder()
                            .maxNestingDepth(MAX_NESTING_DEPTH)
                            .maxStringLength(MAX_STRING_LENGTH)
                            .build())
                    .build())
            .build();

    private final List<ScanReportParser> parsers;

    public ScanReportParsers(List<ScanReportParser> parsers) {
        this.parsers = parsers.stream()
                .sorted(Comparator.comparing(ScanReportParser::format))
                .toList();
    }

    /**
     * Parses {@code body}.
     *
     * @throws ScanReportException when the body is not JSON or not a supported report format
     */
    public ParsedScanReport parse(byte[] body, ScanParseOptions options) {
        if (body == null || body.length == 0) {
            throw new ScanReportException("Empty report");
        }
        JsonNode root;
        try {
            root = MAPPER.readTree(body);
        } catch (Exception e) {
            throw new ScanReportException("Report is not valid JSON: "
                    + TextSupport.abbreviate(TextSupport.collapseWhitespace(e.getMessage()), 200), e);
        }
        if (root == null || !root.isObject()) {
            throw new ScanReportException("Report must be a JSON object");
        }
        for (ScanReportParser parser : parsers) {
            if (parser.accepts(root)) {
                try {
                    return parser.parse(root, options);
                } catch (ScanReportException e) {
                    throw e;
                } catch (RuntimeException e) {
                    throw new ScanReportException("Unreadable " + parser.format() + " report: " + e.getMessage(), e);
                }
            }
        }
        throw new ScanReportException("Unsupported report format; expected SARIF 2.1.0, CycloneDX JSON or "
                + "osv-scanner JSON");
    }

    /** The formats the registered parsers read. */
    public List<ReportFormat> formats() {
        return parsers.stream().map(ScanReportParser::format).toList();
    }
}
