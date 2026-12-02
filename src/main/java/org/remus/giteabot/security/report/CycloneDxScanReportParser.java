package org.remus.giteabot.security.report;

import org.remus.giteabot.security.model.ParsedScanReport;
import org.remus.giteabot.security.model.PackageCoordinates;
import org.remus.giteabot.security.model.ReportFormat;
import org.remus.giteabot.security.model.ScanParseOptions;
import org.remus.giteabot.security.model.VulnerabilitySeverity;
import org.remus.giteabot.util.JsonNodes;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * CycloneDX 1.4–1.6 JSON with a {@code vulnerabilities} array (Trivy, Grype, osv-scanner, cdxgen).
 * One finding per affected component of each vulnerability. The component's location is, in this
 * order: its own path property ({@code syft:location:0:path}, {@code aquasecurity:trivy:FilePath}),
 * the application component that contains it (nested, or via {@code dependencies} — Trivy names
 * that component after the lock file), or unknown.
 */
@Component
public class CycloneDxScanReportParser implements ScanReportParser {

    private static final Pattern RECOMMENDED_VERSION = Pattern.compile(
            "(?:version|to)\\s+v?([0-9][\\w.+\\-]*)", Pattern.CASE_INSENSITIVE);

    /** Package data of one component, with the location it was found at. */
    private record ComponentInfo(String type, String group, String name, String version, String purl,
                                 String manifest, String scope, boolean application) {
    }

    @Override
    public ReportFormat format() {
        return ReportFormat.CYCLONEDX;
    }

    @Override
    public boolean accepts(JsonNode root) {
        return root != null && root.isObject()
                && "cyclonedx".equalsIgnoreCase(JsonNodes.textOrNull(root, "bomFormat"));
    }

    @Override
    public ParsedScanReport parse(JsonNode root, ScanParseOptions options) {
        Map<String, ComponentInfo> components = new HashMap<>();
        Map<String, String> parentOf = new HashMap<>();
        List<String> rawPaths = new ArrayList<>();
        collectComponents(root.path("components"), null, components, parentOf, rawPaths);
        for (JsonNode dependency : root.path("dependencies")) {
            String ref = JsonNodes.textOrNull(dependency, "ref");
            if (ref == null) {
                continue;
            }
            for (JsonNode child : dependency.path("dependsOn")) {
                parentOf.putIfAbsent(child.asString(""), ref);
            }
        }
        String basePath = options.basePath() != null ? options.basePath() : ReportText.commonDirectory(rawPaths);

        JsonNode metadata = root.path("metadata");
        FindingCollector collector = new FindingCollector(options.maxFindings());
        for (JsonNode vulnerability : root.path("vulnerabilities")) {
            if (!vulnerability.isObject() || !vulnerability.path("affects").isArray()
                    || vulnerability.path("affects").isEmpty()) {
                collector.skip();
                continue;
            }
            for (JsonNode affect : vulnerability.path("affects")) {
                String ref = JsonNodes.textOrNull(affect, "ref");
                collector.add(draft(vulnerability, ref, components, parentOf, basePath));
            }
        }
        String[] tool = tool(metadata.path("tools"));
        return collector.toReport(ReportFormat.CYCLONEDX, tool[0], tool[1], commit(root),
                ReportText.parseInstant(JsonNodes.textOrNull(metadata, "timestamp")));
    }

    private FindingDraft draft(JsonNode vulnerability, String ref, Map<String, ComponentInfo> components,
                               Map<String, String> parentOf, String basePath) {
        FindingDraft draft = new FindingDraft();
        draft.addId(JsonNodes.textOrNull(vulnerability, "id"));
        if (!draft.ids.isEmpty()) {
            draft.primaryId = draft.ids.iterator().next();
        }
        for (JsonNode reference : vulnerability.path("references")) {
            draft.addIdsIn(JsonNodes.textOrNull(reference, "id"));
            draft.addReference(JsonNodes.textOrNull(reference.path("source"), "url"));
        }
        for (JsonNode advisory : vulnerability.path("advisories")) {
            draft.addReference(JsonNodes.textOrNull(advisory, "url"));
        }
        draft.addReference(JsonNodes.textOrNull(vulnerability.path("source"), "url"));

        for (JsonNode rating : vulnerability.path("ratings")) {
            draft.raiseSeverity(VulnerabilitySeverity.fromText(JsonNodes.textOrNull(rating, "severity")));
            String method = JsonNodes.textOrNull(rating, "method");
            if (method == null || method.toUpperCase(Locale.ROOT).startsWith("CVSS")) {
                draft.raiseScore(SarifScanReportParser.decimal(JsonNodes.textOrNull(rating, "score")),
                        JsonNodes.textOrNull(rating, "vector"));
            }
        }
        if (draft.severity == VulnerabilitySeverity.UNKNOWN) {
            draft.raiseSeverity(VulnerabilitySeverity.fromScore(draft.cvssScore));
        }
        String description = JsonNodes.textOrNull(vulnerability, "description");
        draft.title = description != null ? description.lines().findFirst().orElse(null)
                : JsonNodes.textOrNull(vulnerability, "detail");
        draft.publishedAt = ReportText.parseInstant(JsonNodes.textOrNull(vulnerability, "published"));
        draft.analysisState = JsonNodes.textOrNull(vulnerability.path("analysis"), "state");
        String recommendation = JsonNodes.textOrNull(vulnerability, "recommendation");
        if (recommendation != null) {
            Matcher matcher = RECOMMENDED_VERSION.matcher(recommendation);
            while (matcher.find()) {
                draft.addFixedVersion(matcher.group(1).replaceAll("[.,;]+$", ""));
            }
        }

        ComponentInfo component = ref == null ? null : components.get(ref);
        if (component == null) {
            // Some tools reference the purl directly instead of a bom-ref.
            PackageCoordinates coordinates = ReportText.parsePurl(ref);
            if (coordinates == null) {
                return draft; // no package: rejected (and counted) by the collector
            }
            draft.manifestPath = ReportText.UNKNOWN_LOCATION;
            draft.applyPurl(ref);
            return draft;
        }
        String manifest = component.manifest();
        String parent = parentOf.get(ref);
        for (int depth = 0; manifest == null && parent != null && depth < 16; depth++) {
            ComponentInfo parentComponent = components.get(parent);
            if (parentComponent == null) {
                break;
            }
            manifest = parentComponent.manifest() != null ? parentComponent.manifest()
                    : parentComponent.application() ? parentComponent.name() : null;
            parent = parentOf.get(parent);
        }
        draft.manifestPath = ReportText.normalizeManifest(manifest, basePath);
        draft.dependencyScope = scope(component.scope());
        if (component.purl() != null) {
            draft.applyPurl(component.purl());
        }
        if (draft.packageName == null) {
            draft.ecosystem = ReportText.purlType(component.type());
            String fullName = component.group() == null ? component.name()
                    : component.group() + ("maven".equals(draft.ecosystem) ? ":" : "/") + component.name();
            draft.applyFullName(fullName);
        }
        if (draft.installedVersion == null) {
            draft.installedVersion = component.version();
        }
        return draft;
    }

    private static void collectComponents(JsonNode array, String parentRef, Map<String, ComponentInfo> out,
                                          Map<String, String> parentOf, List<String> rawPaths) {
        for (JsonNode component : array) {
            String ref = firstNonNull(JsonNodes.textOrNull(component, "bom-ref"), JsonNodes.textOrNull(component, "purl"));
            String manifest = null;
            String type = null;
            for (JsonNode property : component.path("properties")) {
                String name = JsonNodes.textOrNull(property, "name");
                String value = JsonNodes.textOrNull(property, "value");
                if (name == null || value == null) {
                    continue;
                }
                String lower = name.toLowerCase(Locale.ROOT);
                if (manifest == null && (lower.equals("syft:location:0:path") || lower.endsWith(":filepath"))) {
                    manifest = value;
                }
                if (type == null && (lower.equals("syft:package:type") || lower.equals("aquasecurity:trivy:pkgtype")
                        || lower.equals("aquasecurity:trivy:type"))) {
                    type = value;
                }
            }
            boolean application = "application".equalsIgnoreCase(JsonNodes.textOrNull(component, "type"))
                    || "file".equalsIgnoreCase(JsonNodes.textOrNull(component, "type"));
            ComponentInfo info = new ComponentInfo(type, JsonNodes.textOrNull(component, "group"),
                    JsonNodes.textOrNull(component, "name"), JsonNodes.textOrNull(component, "version"),
                    JsonNodes.textOrNull(component, "purl"), manifest, JsonNodes.textOrNull(component, "scope"),
                    application);
            if (manifest != null) {
                rawPaths.add(manifest);
            } else if (application && info.name() != null && info.name().startsWith("/")) {
                rawPaths.add(info.name());
            }
            if (ref != null) {
                out.putIfAbsent(ref, info);
                if (parentRef != null) {
                    parentOf.putIfAbsent(ref, parentRef);
                }
            }
            collectComponents(component.path("components"), ref, out, parentOf, rawPaths);
        }
    }

    /** {@code [name, version]} of the first tool: CycloneDX 1.5+ {@code tools.components} or 1.4 array. */
    private static String[] tool(JsonNode tools) {
        JsonNode first = tools.isArray() ? tools.path(0) : tools.path("components").path(0);
        if (first.isMissingNode()) {
            first = tools.path("services").path(0);
        }
        return new String[]{JsonNodes.textOrNull(first, "name"), JsonNodes.textOrNull(first, "version")};
    }

    /** A commit named in the metadata properties (e.g. {@code vcs:commit} / {@code git:revision}). */
    private static String commit(JsonNode root) {
        for (JsonNode properties : List.of(root.path("metadata").path("properties"),
                root.path("metadata").path("component").path("properties"), root.path("properties"))) {
            for (JsonNode property : properties) {
                String name = JsonNodes.textOrNull(property, "name");
                String value = JsonNodes.textOrNull(property, "value");
                if (name == null || value == null) {
                    continue;
                }
                String lower = name.toLowerCase(Locale.ROOT);
                if ((lower.endsWith("commit") || lower.endsWith("revision") || lower.endsWith("commitsha"))
                        && ReportText.isCommitSha(value)) {
                    return value.strip();
                }
            }
        }
        return null;
    }

    private static String scope(String cycloneDxScope) {
        if (cycloneDxScope == null) {
            return null;
        }
        return switch (cycloneDxScope.toLowerCase(Locale.ROOT)) {
            case "required" -> "runtime";
            case "optional", "excluded" -> "dev";
            default -> null;
        };
    }

    private static String firstNonNull(String a, String b) {
        return a != null ? a : b;
    }
}
