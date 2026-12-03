package org.remus.giteabot.security.report;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.remus.giteabot.security.model.ParsedScanReport;
import org.remus.giteabot.security.model.ReportFormat;
import org.remus.giteabot.security.model.ScanFinding;
import org.remus.giteabot.security.model.ScanParseOptions;
import org.remus.giteabot.security.model.VulnerabilitySeverity;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The same sample project (lodash 4.17.20 and minimist 1.2.5 in {@code package-lock.json}) scanned
 * by five scanner/format combinations must give the same normalised findings.
 */
class ScanReportParsersTest {

    private final ScanReportParsers parsers = new ScanReportParsers(List.of(
            new SarifScanReportParser(), new CycloneDxScanReportParser(), new OsvJsonScanReportParser()));

    /** What must be equal across formats: vulnerability (CVE preferred), package, version, location. */
    private record Normalised(String vulnerability, String packageKey, String version, String manifest) {
    }

    private static final Set<Normalised> EXPECTED = Set.of(
            new Normalised("CVE-2021-23337", "lodash", "4.17.20", "package-lock.json"),
            new Normalised("CVE-2021-44906", "minimist", "1.2.5", "package-lock.json"));

    @ParameterizedTest
    @ValueSource(strings = {"trivy.sarif.json", "grype.sarif.json", "osv-scanner.json", "trivy.cdx.json",
            "grype.cdx.json"})
    void everyFormatYieldsTheSameNormalisedFindings(String fixture) throws IOException {
        ParsedScanReport report = parsers.parse(fixture(fixture), ScanParseOptions.defaults());

        Set<Normalised> normalised = report.findings().stream()
                .map(f -> new Normalised(ReportText.primaryOf(f.allIds()), f.packageKey(), f.installedVersion(),
                        f.manifestPath()))
                .collect(Collectors.toSet());
        assertThat(normalised).isEqualTo(EXPECTED);
        assertThat(report.skippedCount()).isZero();
        assertThat(report.truncated()).isFalse();
        for (ScanFinding finding : report.findings()) {
            assertThat(finding.ecosystem()).isEqualTo("npm");
            assertThat(finding.purl()).startsWith("pkg:npm/" + finding.packageName() + "@");
            assertThat(finding.severity()).isIn(VulnerabilitySeverity.HIGH, VulnerabilitySeverity.CRITICAL);
        }
        ScanFinding lodash = report.findings().stream().filter(f -> f.packageName().equals("lodash")).findFirst()
                .orElseThrow();
        assertThat(lodash.severity()).isEqualTo(VulnerabilitySeverity.HIGH);
        if (!fixture.equals("grype.cdx.json")) { // Grype's CycloneDX output names no fixed version
            assertThat(lodash.fixedVersions()).contains("4.17.21");
        }
    }

    @Test
    void detectsTheFormatFromTheRootKeys() throws IOException {
        assertThat(parsers.parse(fixture("trivy.sarif.json"), ScanParseOptions.defaults()).format())
                .isEqualTo(ReportFormat.SARIF);
        assertThat(parsers.parse(fixture("grype.cdx.json"), ScanParseOptions.defaults()).format())
                .isEqualTo(ReportFormat.CYCLONEDX);
        assertThat(parsers.parse(fixture("osv-scanner.json"), ScanParseOptions.defaults()).format())
                .isEqualTo(ReportFormat.OSV_JSON);
    }

    @Test
    void readsToolAndAliasesWhereTheReportHasThem() throws IOException {
        ParsedScanReport trivy = parsers.parse(fixture("trivy.sarif.json"), ScanParseOptions.defaults());
        assertThat(trivy.toolName()).isEqualTo("Trivy");
        assertThat(trivy.toolVersion()).isEqualTo("0.57.0");

        ParsedScanReport osv = parsers.parse(fixture("osv-scanner.json"), ScanParseOptions.defaults());
        ScanFinding lodash = osv.findings().stream().filter(f -> f.packageName().equals("lodash")).findFirst()
                .orElseThrow();
        assertThat(lodash.allIds()).contains("GHSA-35jh-r3h4-6jhm", "CVE-2021-23337");
        // Only http(s) references survive.
        assertThat(lodash.references()).containsExactly("https://nvd.nist.gov/vuln/detail/CVE-2021-23337");
    }

    @Test
    void aMalformedFindingIsSkippedAndCountedWhileTheRestIsImported() {
        String sarif = """
                {"version":"2.1.0","runs":[{"tool":{"driver":{"name":"Trivy","rules":[]}},"results":[
                  {"ruleId":"CVE-2021-23337","message":{"text":"Package: lodash\\nInstalled Version: 4.17.20"},
                   "locations":[{"physicalLocation":{"artifactLocation":{"uri":"package-lock.json"}}}]},
                  {"ruleId":"not-a-vulnerability","message":{"text":"no package here"}},
                  "garbage"
                ]}]}
                """;
        ParsedScanReport report = parsers.parse(sarif.getBytes(StandardCharsets.UTF_8), ScanParseOptions.defaults());

        assertThat(report.findings()).hasSize(1);
        assertThat(report.skippedCount()).isEqualTo(2);
        assertThat(report.truncated()).isFalse();
    }

    @Test
    void moreFindingsThanTheLimitMakeThePartialFlag() throws IOException {
        ParsedScanReport report = parsers.parse(fixture("trivy.sarif.json"), new ScanParseOptions(1, null));

        assertThat(report.findings()).hasSize(1);
        assertThat(report.truncated()).isTrue();
    }

    @Test
    void aHugeReportIsCappedAtTheDefaultLimit() {
        StringBuilder sb = new StringBuilder("{\"bomFormat\":\"CycloneDX\",\"components\":[");
        int count = ScanParseOptions.DEFAULT_MAX_FINDINGS + 10;
        for (int i = 0; i < count; i++) {
            sb.append(i == 0 ? "" : ",").append("{\"bom-ref\":\"c").append(i)
                    .append("\",\"name\":\"pkg").append(i).append("\",\"version\":\"1.0.0\",\"purl\":\"pkg:npm/pkg")
                    .append(i).append("@1.0.0\"}");
        }
        sb.append("],\"vulnerabilities\":[");
        for (int i = 0; i < count; i++) {
            sb.append(i == 0 ? "" : ",").append("{\"id\":\"CVE-2024-").append(10000 + i)
                    .append("\",\"affects\":[{\"ref\":\"c").append(i).append("\"}]}");
        }
        sb.append("]}");

        ParsedScanReport report = parsers.parse(sb.toString().getBytes(StandardCharsets.UTF_8),
                ScanParseOptions.defaults());

        assertThat(report.findings()).hasSize(ScanParseOptions.DEFAULT_MAX_FINDINGS);
        assertThat(report.truncated()).isTrue();
    }

    @Test
    void rejectsNonJsonAndUnknownFormats() {
        assertThatThrownBy(() -> parsers.parse("not json".getBytes(StandardCharsets.UTF_8), ScanParseOptions.defaults()))
                .isInstanceOf(ScanReportException.class);
        assertThatThrownBy(() -> parsers.parse("{\"hello\":1}".getBytes(StandardCharsets.UTF_8),
                ScanParseOptions.defaults()))
                .isInstanceOf(ScanReportException.class)
                .hasMessageContaining("Unsupported report format");
        assertThatThrownBy(() -> parsers.parse(new byte[0], ScanParseOptions.defaults()))
                .isInstanceOf(ScanReportException.class);
    }

    @Test
    void untrustedTextIsCutToColumnSize() {
        String longTitle = "x".repeat(5_000);
        String sarif = """
                {"version":"2.1.0","runs":[{"tool":{"driver":{"name":"Trivy","rules":[
                  {"id":"CVE-2021-23337","shortDescription":{"text":"%s"},"helpUri":"javascript:alert(1)"}]}},
                 "results":[{"ruleId":"CVE-2021-23337","ruleIndex":0,
                   "message":{"text":"Package: lodash\\nInstalled Version: 4.17.20"},
                   "locations":[{"physicalLocation":{"artifactLocation":{"uri":"package-lock.json"}}}]}]}]}
                """.formatted(longTitle);
        ScanFinding finding = parsers.parse(sarif.getBytes(StandardCharsets.UTF_8), ScanParseOptions.defaults())
                .findings().getFirst();

        assertThat(finding.title()).hasSize(ReportText.MAX_TITLE);
        assertThat(finding.references()).isEmpty();
    }

    @Test
    void basePathIsStrippedFromAbsoluteLocations() {
        String osv = """
                {"results":[{"source":{"path":"/work/head/frontend/package-lock.json"},"packages":[
                  {"package":{"name":"lodash","version":"4.17.20","ecosystem":"npm"},
                   "vulnerabilities":[{"id":"GHSA-35jh-r3h4-6jhm","aliases":["CVE-2021-23337"]}]}]}]}
                """;
        ScanFinding finding = parsers.parse(osv.getBytes(StandardCharsets.UTF_8),
                new ScanParseOptions(100, "/work/head")).findings().getFirst();

        assertThat(finding.manifestPath()).isEqualTo("frontend/package-lock.json");
    }

    static byte[] fixture(String name) throws IOException {
        try (InputStream in = ScanReportParsersTest.class.getResourceAsStream("/security/reports/" + name)) {
            if (in == null) {
                throw new IOException("Missing fixture " + name);
            }
            return in.readAllBytes();
        }
    }
}
