package org.remus.giteabot.security.report;

import org.remus.giteabot.security.model.ParsedScanReport;
import org.remus.giteabot.security.model.ReportFormat;
import org.remus.giteabot.security.model.ScanParseOptions;
import org.remus.giteabot.security.model.VulnerabilitySeverity;
import org.remus.giteabot.util.JsonNodes;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * osv-scanner's native JSON ({@code osv-scanner --format json}): {@code results[].packages[]} with
 * the vulnerabilities and their {@code groups}. One finding per group — a group already unites the
 * IDs (and aliases) osv-scanner considers the same vulnerability. Source paths are absolute; the
 * parser strips {@code basePath} or the directory common to all of them.
 */
@Component
public class OsvJsonScanReportParser implements ScanReportParser {

    @Override
    public ReportFormat format() {
        return ReportFormat.OSV_JSON;
    }

    @Override
    public boolean accepts(JsonNode root) {
        if (root == null || !root.isObject() || !root.path("results").isArray()) {
            return false;
        }
        JsonNode first = root.path("results").path(0);
        return first.isMissingNode() || first.has("packages") || first.has("source");
    }

    @Override
    public ParsedScanReport parse(JsonNode root, ScanParseOptions options) {
        List<String> rawPaths = new ArrayList<>();
        for (JsonNode result : root.path("results")) {
            rawPaths.add(JsonNodes.textOrNull(result.path("source"), "path"));
        }
        String basePath = options.basePath() != null ? options.basePath() : ReportText.commonDirectory(rawPaths);
        FindingCollector collector = new FindingCollector(options.maxFindings());
        for (JsonNode result : root.path("results")) {
            String manifest = ReportText.normalizeManifest(JsonNodes.textOrNull(result.path("source"), "path"), basePath);
            for (JsonNode pkg : result.path("packages")) {
                parsePackage(pkg, manifest, collector);
            }
        }
        return collector.toReport(ReportFormat.OSV_JSON, "osv-scanner", null, null, null);
    }

    private void parsePackage(JsonNode pkg, String manifest, FindingCollector collector) {
        JsonNode info = pkg.path("package");
        Map<String, JsonNode> vulnerabilities = new LinkedHashMap<>();
        for (JsonNode vulnerability : pkg.path("vulnerabilities")) {
            String id = ReportText.normalizeId(JsonNodes.textOrNull(vulnerability, "id"));
            if (id == null) {
                collector.skip();
                continue;
            }
            vulnerabilities.putIfAbsent(id, vulnerability);
        }
        List<Set<String>> groups = new ArrayList<>();
        Set<String> grouped = new LinkedHashSet<>();
        Map<Integer, String> maxSeverity = new LinkedHashMap<>();
        for (JsonNode group : pkg.path("groups")) {
            Set<String> ids = new LinkedHashSet<>();
            for (JsonNode id : group.path("ids")) {
                String normalized = ReportText.normalizeId(id.asString(""));
                if (normalized != null) {
                    ids.add(normalized);
                }
            }
            for (JsonNode alias : group.path("aliases")) {
                String normalized = ReportText.normalizeId(alias.asString(""));
                if (normalized != null) {
                    ids.add(normalized);
                }
            }
            if (ids.isEmpty()) {
                continue;
            }
            maxSeverity.put(groups.size(), JsonNodes.textOrNull(group, "max_severity"));
            groups.add(ids);
            grouped.addAll(ids);
        }
        // Vulnerabilities outside every group (older osv-scanner versions) form a group of their own.
        for (String id : vulnerabilities.keySet()) {
            if (!grouped.contains(id)) {
                groups.add(new LinkedHashSet<>(Set.of(id)));
            }
        }
        for (int i = 0; i < groups.size(); i++) {
            collector.add(draft(groups.get(i), maxSeverity.get(i), vulnerabilities, info, manifest));
        }
    }

    private FindingDraft draft(Set<String> groupIds, String maxSeverity, Map<String, JsonNode> vulnerabilities,
                               JsonNode info, String manifest) {
        FindingDraft draft = new FindingDraft();
        groupIds.forEach(draft::addId);
        List<JsonNode> members = new ArrayList<>();
        for (String id : groupIds) {
            JsonNode vulnerability = vulnerabilities.get(id);
            if (vulnerability != null) {
                members.add(vulnerability);
                for (JsonNode alias : vulnerability.path("aliases")) {
                    draft.addId(alias.asString(""));
                }
            }
        }
        draft.manifestPath = manifest;
        draft.ecosystem = ReportText.purlType(JsonNodes.textOrNull(info, "ecosystem"));
        draft.installedVersion = JsonNodes.textOrNull(info, "version");
        draft.applyFullName(JsonNodes.textOrNull(info, "name"));
        draft.raiseScore(SarifScanReportParser.decimal(maxSeverity), null);
        draft.raiseSeverity(VulnerabilitySeverity.fromScore(draft.cvssScore));
        String packageName = JsonNodes.textOrNull(info, "name");
        for (JsonNode vulnerability : members) {
            draft.raiseSeverity(VulnerabilitySeverity.fromText(
                    JsonNodes.textOrNull(vulnerability.path("database_specific"), "severity")));
            if (draft.title == null) {
                draft.title = firstNonNull(JsonNodes.textOrNull(vulnerability, "summary"),
                        firstLine(JsonNodes.textOrNull(vulnerability, "details")));
            }
            if (draft.publishedAt == null) {
                draft.publishedAt = ReportText.parseInstant(JsonNodes.textOrNull(vulnerability, "published"));
            }
            for (JsonNode severity : vulnerability.path("severity")) {
                String score = JsonNodes.textOrNull(severity, "score");
                if (score != null && score.startsWith("CVSS:") && draft.cvssVector == null) {
                    draft.cvssVector = ReportText.clipLine(score, 255);
                }
            }
            for (JsonNode reference : vulnerability.path("references")) {
                draft.addReference(JsonNodes.textOrNull(reference, "url"));
            }
            for (JsonNode affected : vulnerability.path("affected")) {
                String affectedName = JsonNodes.textOrNull(affected.path("package"), "name");
                if (affectedName != null && packageName != null && !affectedName.equalsIgnoreCase(packageName)) {
                    continue;
                }
                for (JsonNode range : affected.path("ranges")) {
                    for (JsonNode event : range.path("events")) {
                        draft.addFixedVersion(JsonNodes.textOrNull(event, "fixed"));
                    }
                }
            }
        }
        return draft;
    }

    private static String firstLine(String text) {
        return text == null ? null : text.lines().filter(l -> !l.isBlank()).findFirst().orElse(null);
    }

    private static String firstNonNull(String a, String b) {
        return a != null ? a : b;
    }
}
