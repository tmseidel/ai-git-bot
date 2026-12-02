package org.remus.giteabot.security.report;

import org.junit.jupiter.api.Test;
import org.remus.giteabot.security.model.PackageCoordinates;

import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ReportTextTest {

    @Test
    void parsesPackageUrls() {
        assertThat(ReportText.parsePurl("pkg:maven/org.springframework/spring-webmvc@6.1.10?type=jar"))
                .isEqualTo(new PackageCoordinates("maven", "org.springframework", "spring-webmvc", "6.1.10"));
        assertThat(ReportText.parsePurl("pkg:npm/%40angular/core@17.0.0"))
                .isEqualTo(new PackageCoordinates("npm", "@angular", "core", "17.0.0"));
        assertThat(ReportText.parsePurl("pkg:npm/lodash"))
                .isEqualTo(new PackageCoordinates("npm", null, "lodash", null));
        assertThat(ReportText.parsePurl("not-a-purl")).isNull();
    }

    @Test
    void normalisesManifestPaths() {
        assertThat(ReportText.normalizeManifest("/package-lock.json", null)).isEqualTo("package-lock.json");
        assertThat(ReportText.normalizeManifest("file:///tmp/head/a/pom.xml", "/tmp/head")).isEqualTo("a/pom.xml");
        assertThat(ReportText.normalizeManifest("./web\\yarn.lock", null)).isEqualTo("web/yarn.lock");
        assertThat(ReportText.normalizeManifest(null, null)).isEqualTo(ReportText.UNKNOWN_LOCATION);
    }

    @Test
    void findsTheCommonDirectoryOfAbsolutePaths() {
        assertThat(ReportText.commonDirectory(List.of("/tmp/head/a/package-lock.json", "/tmp/head/b/go.sum")))
                .isEqualTo("/tmp/head/");
        assertThat(ReportText.commonDirectory(List.of("package-lock.json"))).isNull();
        assertThat(ReportText.commonDirectory(List.of("/a/x", "/b/y"))).isNull();
    }

    @Test
    void keepsOnlyHttpUrls() {
        assertThat(ReportText.httpUrl("https://nvd.nist.gov/vuln/detail/CVE-2021-23337")).isNotNull();
        assertThat(ReportText.httpUrl("javascript:alert(1)")).isNull();
        assertThat(ReportText.httpUrl("ftp://example.com/x")).isNull();
        assertThat(ReportText.httpUrl("data:text/html,hi")).isNull();
    }

    @Test
    void extractsAndPrefersVulnerabilityIds() {
        assertThat(ReportText.idsIn("Package 'x@1' is vulnerable to 'ghsa-35JH-r3h4-6jhm' (also known as 'cve-2021-23337')"))
                .containsExactly("GHSA-35jh-r3h4-6jhm", "CVE-2021-23337");
        assertThat(ReportText.idsIn("CVE-2021-23337-lodash")).containsExactly("CVE-2021-23337");
        assertThat(ReportText.primaryOf(List.of("GO-2022-0001", "GHSA-35jh-r3h4-6jhm", "CVE-2021-23337")))
                .isEqualTo("CVE-2021-23337");
        assertThat(ReportText.primaryOf(List.of("GO-2022-0001", "GHSA-35jh-r3h4-6jhm")))
                .isEqualTo("GHSA-35jh-r3h4-6jhm");
    }

    @Test
    void splitsScannerPackageNames() {
        assertThat(Arrays.asList(ReportText.splitName("maven", "org.yaml:snakeyaml")))
                .containsExactly("org.yaml", "snakeyaml");
        assertThat(Arrays.asList(ReportText.splitName("npm", "@angular/core"))).containsExactly("@angular", "core");
        assertThat(Arrays.asList(ReportText.splitName("npm", "lodash"))).containsExactly(null, "lodash");
    }

    @Test
    void stripsControlCharacters() {
        assertThat(ReportText.clip("a\u0000b\u001bc", 10)).isEqualTo("abc");
        assertThat(ReportText.clipLine("a\n\n  b", 10)).isEqualTo("a b");
    }
}
