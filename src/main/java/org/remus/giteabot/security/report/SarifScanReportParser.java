package org.remus.giteabot.security.report;

import org.remus.giteabot.security.model.ParsedScanReport;
import org.remus.giteabot.security.model.ReportFormat;
import org.remus.giteabot.security.model.ScanParseOptions;
import org.remus.giteabot.security.model.VulnerabilitySeverity;
import org.remus.giteabot.util.JsonNodes;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.MissingNode;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * SARIF 2.1.0 vulnerability reports as written by Trivy, Grype, osv-scanner and Snyk. SARIF has no
 * package fields, so the package comes from a purl in the rule or result properties when there is
 * one, otherwise from the scanner's message wording:
 * <ul>
 *     <li>Trivy: {@code Package: lodash / Installed Version: 4.17.20 / Fixed Version: 4.17.21};</li>
 *     <li>Grype: {@code ... package: lodash, version 4.17.20 was found at: /package-lock.json},
 *     plus {@code Fix Version:} / {@code Type:} lines in the rule help;</li>
 *     <li>osv-scanner: {@code Package 'lodash@4.17.20' is vulnerable to 'GHSA-...' (also known as 'CVE-...')}.</li>
 * </ul>
 * The location is the result's first artifact URI. Aliases come from the rule ID, the message,
 * {@code deprecatedIds} and {@code Link:} lines of the rule help — never from free description
 * text, which may mention unrelated vulnerabilities.
 */
@Component
public class SarifScanReportParser implements ScanReportParser {

    private static final Pattern TRIVY_PACKAGE = Pattern.compile("(?m)^\\s*Package:\\s*(\\S+)\\s*$");
    private static final Pattern TRIVY_VERSION = Pattern.compile("(?m)^\\s*Installed Version:\\s*(\\S+)\\s*$");
    private static final Pattern FIXED_VERSION = Pattern.compile("(?mi)^\\s*Fix(?:ed)? Versions?:\\s*(.+?)\\s*$");
    private static final Pattern SEVERITY_LINE = Pattern.compile("(?mi)^\\s*Severity:\\s*(\\w+)\\s*$");
    private static final Pattern TYPE_LINE = Pattern.compile("(?mi)^\\s*Type:\\s*(\\S+)\\s*$");
    private static final Pattern VERSION_LINE = Pattern.compile("(?mi)^\\s*Version:\\s*(\\S+)\\s*$");
    private static final Pattern LOCATION_LINE = Pattern.compile("(?mi)^\\s*Location:\\s*(\\S+)\\s*$");
    private static final Pattern LINK_LINE = Pattern.compile("(?mi)^\\s*Link:\\s*(.+)$");
    private static final Pattern GRYPE_MESSAGE = Pattern.compile(
            "package:\\s*(\\S+?),\\s*version\\s+(\\S+?)\\s+was found(?:\\s+at:\\s*(\\S+))?", Pattern.CASE_INSENSITIVE);
    private static final Pattern OSV_MESSAGE = Pattern.compile("Package '(.+)@([^'@]+)'");
    private static final Pattern ALSO_KNOWN_AS = Pattern.compile("also known as ([^)]*)", Pattern.CASE_INSENSITIVE);

    @Override
    public ReportFormat format() {
        return ReportFormat.SARIF;
    }

    @Override
    public boolean accepts(JsonNode root) {
        if (root == null || !root.isObject() || !root.path("runs").isArray()) {
            return false;
        }
        String schema = JsonNodes.textOrNull(root, "$schema");
        String version = JsonNodes.textOrNull(root, "version");
        return (schema != null && schema.toLowerCase(Locale.ROOT).contains("sarif"))
                || (version != null && version.startsWith("2."));
    }

    @Override
    public ParsedScanReport parse(JsonNode root, ScanParseOptions options) {
        FindingCollector collector = new FindingCollector(options.maxFindings());
        String toolName = null;
        String toolVersion = null;
        String commit = null;
        Instant scannedAt = null;
        for (JsonNode run : root.path("runs")) {
            JsonNode driver = run.path("tool").path("driver");
            if (toolName == null) {
                toolName = JsonNodes.textOrNull(driver, "name");
                toolVersion = firstText(driver, "version", "semanticVersion");
            }
            if (commit == null) {
                commit = JsonNodes.textOrNull(run.path("versionControlProvenance").path(0), "revisionId");
            }
            if (scannedAt == null) {
                JsonNode invocation = run.path("invocations").path(0);
                scannedAt = ReportText.parseInstant(firstText(invocation, "endTimeUtc", "startTimeUtc"));
            }
            parseRun(run, driver, options, collector);
        }
        return collector.toReport(ReportFormat.SARIF, toolName, toolVersion, commit, scannedAt);
    }

    private void parseRun(JsonNode run, JsonNode driver, ScanParseOptions options, FindingCollector collector) {
        List<JsonNode> rules = new ArrayList<>();
        Map<String, JsonNode> rulesById = new HashMap<>();
        for (JsonNode rule : driver.path("rules")) {
            rules.add(rule);
            String id = JsonNodes.textOrNull(rule, "id");
            if (id != null) {
                rulesById.putIfAbsent(id, rule);
            }
        }
        JsonNode results = run.path("results");
        String basePath = options.basePath() != null ? options.basePath() : baseUri(run);
        if (basePath == null) {
            List<String> uris = new ArrayList<>();
            for (JsonNode result : results) {
                uris.add(stripFileScheme(artifactUri(result)));
            }
            basePath = ReportText.commonDirectory(uris);
        }
        for (JsonNode result : results) {
            if (!result.isObject()) {
                collector.skip();
                continue;
            }
            JsonNode rule = ruleOf(result, rules, rulesById);
            collector.add(draft(result, rule, basePath));
        }
    }

    private FindingDraft draft(JsonNode result, JsonNode rule, String basePath) {
        FindingDraft draft = new FindingDraft();
        String ruleId = firstNonNull(JsonNodes.textOrNull(result, "ruleId"), JsonNodes.textOrNull(rule, "id"));
        String message = firstNonNull(JsonNodes.textOrNull(result.path("message"), "text"),
                JsonNodes.textOrNull(result.path("message"), "markdown"));
        String help = firstNonNull(JsonNodes.textOrNull(rule.path("help"), "text"),
                JsonNodes.textOrNull(rule.path("help"), "markdown"));

        // IDs: the rule ID first (it names the vulnerability), then the explicit alias sources.
        draft.addIdsIn(ruleId);
        if (!draft.ids.isEmpty()) {
            draft.primaryId = draft.ids.iterator().next();
        }
        draft.addIdsIn(message == null ? null : firstGroup(ALSO_KNOWN_AS, message));
        if (draft.primaryId == null) {
            draft.addIdsIn(message);
        }
        for (JsonNode deprecated : rule.path("deprecatedIds")) {
            draft.addId(deprecated.asString(""));
        }
        if (help != null) {
            Matcher links = LINK_LINE.matcher(help);
            while (links.find()) {
                draft.addIdsIn(links.group(1));
            }
        }

        JsonNode ruleProperties = rule.path("properties");
        JsonNode resultProperties = result.path("properties");

        // Package identity: an explicit purl wins over message wording.
        String purl = firstNonNull(JsonNodes.textOrNull(resultProperties, "purl"),
                textAt(ruleProperties.path("purls"), 0),
                textAt(resultProperties.path("purls"), 0));
        String rawUri = artifactUri(result);
        if (rawUri == null && help != null) {
            rawUri = firstGroup(LOCATION_LINE, help);
        }
        draft.manifestPath = ReportText.normalizeManifest(stripFileScheme(rawUri), basePath);
        if (help != null) {
            draft.ecosystem = ReportText.purlType(firstGroup(TYPE_LINE, help));
        }
        if (purl != null) {
            draft.applyPurl(purl);
        }
        String text = message == null ? "" : message;
        Matcher grype = GRYPE_MESSAGE.matcher(text);
        Matcher osv = OSV_MESSAGE.matcher(text);
        if (grype.find()) {
            draft.applyFullName(grype.group(1));
            draft.installedVersion = firstNonNull(draft.installedVersion, grype.group(2));
        } else if (osv.find()) {
            draft.applyFullName(osv.group(1));
            draft.installedVersion = firstNonNull(draft.installedVersion, osv.group(2));
        } else {
            draft.applyFullName(firstGroup(TRIVY_PACKAGE, text));
            draft.installedVersion = firstNonNull(draft.installedVersion, firstGroup(TRIVY_VERSION, text));
        }
        if (draft.installedVersion == null && help != null) {
            draft.installedVersion = firstGroup(VERSION_LINE, help);
        }

        String fixed = firstNonNull(firstGroup(FIXED_VERSION, text), help == null ? null : firstGroup(FIXED_VERSION, help));
        if (fixed != null) {
            for (String version : fixed.split("[,\\s]+")) {
                if (!version.isBlank() && !version.equalsIgnoreCase("unknown")) {
                    draft.addFixedVersion(version);
                }
            }
        }

        // Severity: tags, then the CVSS-based security-severity, then the message / SARIF level.
        for (JsonNode tag : ruleProperties.path("tags")) {
            draft.raiseSeverity(VulnerabilitySeverity.fromText(tag.asString("")));
        }
        BigDecimal score = decimal(firstNonNull(JsonNodes.textOrNull(ruleProperties, "security-severity"),
                JsonNodes.textOrNull(resultProperties, "security-severity")));
        draft.raiseScore(score, null);
        if (draft.severity == VulnerabilitySeverity.UNKNOWN) {
            draft.raiseSeverity(VulnerabilitySeverity.fromText(firstGroup(SEVERITY_LINE, text)));
        }
        if (draft.severity == VulnerabilitySeverity.UNKNOWN) {
            draft.raiseSeverity(VulnerabilitySeverity.fromScore(score));
        }
        if (draft.severity == VulnerabilitySeverity.UNKNOWN) {
            draft.raiseSeverity(severityOfLevel(firstNonNull(JsonNodes.textOrNull(result, "level"),
                    JsonNodes.textOrNull(rule.path("defaultConfiguration"), "level"))));
        }

        draft.title = firstNonNull(JsonNodes.textOrNull(rule.path("shortDescription"), "text"),
                JsonNodes.textOrNull(rule.path("fullDescription"), "text"));
        draft.addReference(JsonNodes.textOrNull(rule, "helpUri"));
        return draft;
    }

    private static JsonNode ruleOf(JsonNode result, List<JsonNode> rules, Map<String, JsonNode> rulesById) {
        JsonNode index = result.get("ruleIndex");
        if (index != null && index.canConvertToInt() && index.asInt() >= 0 && index.asInt() < rules.size()) {
            return rules.get(index.asInt());
        }
        String ruleId = JsonNodes.textOrNull(result, "ruleId");
        JsonNode rule = ruleId == null ? null : rulesById.get(ruleId);
        return rule == null ? MissingNode.getInstance() : rule;
    }

    private static String artifactUri(JsonNode result) {
        JsonNode location = result.path("locations").path(0);
        String uri = JsonNodes.textOrNull(location.path("physicalLocation").path("artifactLocation"), "uri");
        if (uri == null) {
            uri = JsonNodes.textOrNull(location.path("logicalLocations").path(0), "fullyQualifiedName");
        }
        return uri;
    }

    /** The {@code file://} directory a run's relative URIs are resolved against, if it declares one. */
    private static String baseUri(JsonNode run) {
        JsonNode bases = run.path("originalUriBaseIds");
        if (!bases.isObject()) {
            return null;
        }
        for (var entry : bases.properties()) {
            String uri = JsonNodes.textOrNull(entry.getValue(), "uri");
            if (uri != null && uri.regionMatches(true, 0, "file://", 0, 7)) {
                return stripFileScheme(uri);
            }
        }
        return null;
    }

    private static String stripFileScheme(String uri) {
        if (uri == null) {
            return null;
        }
        return uri.regionMatches(true, 0, "file://", 0, 7) ? uri.substring(7) : uri;
    }

    private static VulnerabilitySeverity severityOfLevel(String level) {
        if (level == null) {
            return VulnerabilitySeverity.UNKNOWN;
        }
        return switch (level.toLowerCase(Locale.ROOT)) {
            case "error" -> VulnerabilitySeverity.HIGH;
            case "warning" -> VulnerabilitySeverity.MEDIUM;
            case "note" -> VulnerabilitySeverity.LOW;
            default -> VulnerabilitySeverity.UNKNOWN;
        };
    }

    static BigDecimal decimal(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return new BigDecimal(value.strip());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String firstGroup(Pattern pattern, String text) {
        if (text == null) {
            return null;
        }
        Matcher matcher = pattern.matcher(text);
        return matcher.find() ? matcher.group(1) : null;
    }

    private static String textAt(JsonNode array, int index) {
        JsonNode value = array == null ? null : array.get(index);
        return value == null || value.isNull() || !value.isString() ? null : value.asString();
    }

    private static String firstText(JsonNode node, String... fields) {
        for (String field : fields) {
            String value = JsonNodes.textOrNull(node, field);
            if (value != null && !value.isBlank()) {
                return value;
            }
        }
        return null;
    }

    @SafeVarargs
    private static <T> T firstNonNull(T... values) {
        for (T value : values) {
            if (value != null) {
                return value;
            }
        }
        return null;
    }
}
