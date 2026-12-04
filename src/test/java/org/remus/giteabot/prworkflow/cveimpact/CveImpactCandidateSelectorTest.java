package org.remus.giteabot.prworkflow.cveimpact;

import org.junit.jupiter.api.Test;
import org.remus.giteabot.prworkflow.cveimpact.model.CandidateSelection;
import org.remus.giteabot.prworkflow.cveimpact.model.ImpactCandidate;
import org.remus.giteabot.security.model.VulnerabilitySeverity;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class CveImpactCandidateSelectorTest {

    static final ImpactCandidate JACKSON = finding(1, "CVE-2020-36518", "Deeply nested JSON",
            VulnerabilitySeverity.HIGH, "maven", "com.fasterxml.jackson.core", "jackson-databind", "2.12.5", "pom.xml");
    static final ImpactCandidate SNAKEYAML = finding(2, "CVE-2022-1471", "Arbitrary code execution",
            VulnerabilitySeverity.CRITICAL, "maven", "org.yaml", "snakeyaml", "1.33", "pom.xml");
    static final ImpactCandidate LODASH = finding(3, "CVE-2021-23337", "Command injection",
            VulnerabilitySeverity.HIGH, "npm", null, "lodash", "4.17.20", "package-lock.json");

    static final String DIFF = """
            diff --git a/src/main/java/acme/ImportController.java b/src/main/java/acme/ImportController.java
            new file mode 100644
            --- /dev/null
            +++ b/src/main/java/acme/ImportController.java
            @@ -0,0 +1,4 @@
            +package acme;
            +import com.fasterxml.jackson.databind.ObjectMapper;
            +class ImportController {
            +}
            diff --git a/src/main/java/acme/Config.java b/src/main/java/acme/Config.java
            --- a/src/main/java/acme/Config.java
            +++ b/src/main/java/acme/Config.java
            @@ -10,4 +10,3 @@ class Config {
             package acme;
            -import org.yaml.snakeyaml.Yaml;
             class Config {
             }
            diff --git a/web/app.js b/web/app.js
            --- a/web/app.js
            +++ b/web/app.js
            @@ -1,2 +1,2 @@
            -const x = 1;
            +const x = 2; // lodash mentioned in a comment only
            """;

    static ImpactCandidate finding(int ordinal, String id, String title, VulnerabilitySeverity severity,
                                   String ecosystem, String namespace, String name, String version,
                                   String manifest) {
        return new ImpactCandidate((long) ordinal, 100L + ordinal, null, ordinal, id, List.of(), title, severity,
                ecosystem, namespace, name, version, manifest);
    }

    @Test
    void everyFindingOfAnEcosystemWhoseSourcesChangeIsACandidateWithItsImportsAsHints() {
        CandidateSelection selection = CveImpactCandidateSelector.select(List.of(JACKSON, SNAKEYAML, LODASH), DIFF, 25);

        assertThat(selection.selected()).extracting(m -> m.candidate().vulnerabilityId())
                // highest severity first; within a severity, candidates with hints first
                .containsExactly("CVE-2022-1471", "CVE-2020-36518", "CVE-2021-23337");
        assertThat(selection.overLimit()).isEmpty();
        assertThat(selection.selected().get(0).referencingLines()).containsExactly(
                "-src/main/java/acme/Config.java:11: import org.yaml.snakeyaml.Yaml;");
        assertThat(selection.selected().get(1).referencingLines()).containsExactly(
                "+src/main/java/acme/ImportController.java:2: import com.fasterxml.jackson.databind.ObjectMapper;");
        // app.js changed, but not lodash's imports: still a candidate, without hints.
        assertThat(selection.selected().get(2).referencingLines()).isEmpty();
    }

    @Test
    void aNewCallThroughAnExistingImportIsACandidate() {
        String diff = """
                diff --git a/src/main/java/acme/Api.java b/src/main/java/acme/Api.java
                --- a/src/main/java/acme/Api.java
                +++ b/src/main/java/acme/Api.java
                @@ -20,2 +20,3 @@ class Api {
                   Object read(String body) {
                +    return mapper.readTree(body);
                   }
                """;

        CandidateSelection selection = CveImpactCandidateSelector.select(List.of(JACKSON, LODASH), diff, 25);

        assertThat(selection.selected()).singleElement().satisfies(m -> {
            assertThat(m.candidate().vulnerabilityId()).isEqualTo("CVE-2020-36518");
            assertThat(m.referencingLines()).isEmpty();
        });
    }

    @Test
    void aManifestChangeAloneIsEnoughAndItsLinesAreHints() {
        String diff = """
                diff --git a/pom.xml b/pom.xml
                --- a/pom.xml
                +++ b/pom.xml
                @@ -40,3 +40,3 @@
                   <dependency>
                -    <artifactId>jackson-databind</artifactId><version>2.12.4</version>
                +    <artifactId>jackson-databind</artifactId><version>2.12.5</version>
                   </dependency>
                """;

        CandidateSelection selection = CveImpactCandidateSelector.select(List.of(SNAKEYAML, JACKSON, LODASH), diff, 25);

        // Every Maven finding is a candidate (a manifest change can move any dependency); npm is not.
        assertThat(selection.selected()).extracting(m -> m.candidate().vulnerabilityId())
                .containsExactly("CVE-2022-1471", "CVE-2020-36518");
        assertThat(selection.selected().get(0).referencingLines()).isEmpty();
        assertThat(selection.selected().get(1).referencingLines()).containsExactly(
                "-pom.xml:41: <artifactId>jackson-databind</artifactId><version>2.12.4</version>",
                "+pom.xml:41: <artifactId>jackson-databind</artifactId><version>2.12.5</version>");
    }

    @Test
    void aChangeOfTheFindingsOwnManifestCountsAlsoUnderAnUnknownName() {
        ImpactCandidate custom = finding(5, "CVE-2024-0001", null, VulnerabilitySeverity.LOW, "maven", "org.acme",
                "acme-lib", "1.0", "deps/libs.versions.toml");
        String diff = """
                diff --git a/deps/libs.versions.toml b/deps/libs.versions.toml
                --- a/deps/libs.versions.toml
                +++ b/deps/libs.versions.toml
                @@ -1 +1 @@
                -acme-lib = "0.9"
                +acme-lib = "1.0"
                """;

        assertThat(CveImpactCandidateSelector.select(List.of(custom), diff, 25).selected()).singleElement()
                .satisfies(m -> assertThat(m.referencingLines()).hasSize(2));
    }

    @Test
    void candidatesBeyondTheLimitAreReportedAsOverTheLimit() {
        CandidateSelection selection = CveImpactCandidateSelector.select(List.of(JACKSON, SNAKEYAML), DIFF, 1);

        assertThat(selection.selected()).extracting(m -> m.candidate().vulnerabilityId()).containsExactly("CVE-2022-1471");
        assertThat(selection.overLimit()).extracting(ImpactCandidate::vulnerabilityId).containsExactly("CVE-2020-36518");
    }

    @Test
    void changesOutsideTheEcosystemsSourceAndManifestFilesDoNotCount() {
        String docs = """
                diff --git a/README.md b/README.md
                --- a/README.md
                +++ b/README.md
                @@ -1 +1 @@
                -import com.fasterxml.jackson.databind.ObjectMapper;
                +import com.fasterxml.jackson.databind.ObjectMapper; // docs
                diff --git a/web/package.json b/web/package.json
                --- a/web/package.json
                +++ b/web/package.json
                @@ -1 +1 @@
                -"left-pad": "1.0.0"
                +"left-pad": "1.0.1"
                """;

        assertThat(CveImpactCandidateSelector.select(List.of(JACKSON), docs, 25).isEmpty()).isTrue();
        // ... but the npm manifest change makes lodash a candidate.
        assertThat(CveImpactCandidateSelector.select(List.of(LODASH), docs, 25).selected()).hasSize(1);
    }

    @Test
    void npmMatchesTheModuleNameButNotALongerOne() {
        String diff = """
                diff --git a/web/a.ts b/web/a.ts
                --- a/web/a.ts
                +++ b/web/a.ts
                @@ -1,1 +1,3 @@
                 const a = 1;
                +import debounce from 'lodash-es/debounce';
                +} from "lodash/fp";
                """;

        CandidateSelection selection = CveImpactCandidateSelector.select(List.of(LODASH), diff, 25);

        assertThat(selection.selected()).singleElement().satisfies(m -> assertThat(m.referencingLines())
                .containsExactly("+web/a.ts:3: } from \"lodash/fp\";"));
    }

    @Test
    void goImportBlocksCountWithoutTheImportKeyword() {
        ImpactCandidate jwt = finding(4, "CVE-2020-26160", null, VulnerabilitySeverity.HIGH, "golang",
                "github.com/dgrijalva", "jwt-go", "3.2.0", "go.mod");
        String diff = """
                diff --git a/auth/token.go b/auth/token.go
                --- a/auth/token.go
                +++ b/auth/token.go
                @@ -1,3 +1,4 @@
                 import (
                 \t"fmt"
                +\t"github.com/dgrijalva/jwt-go"
                 )
                """;

        assertThat(CveImpactCandidateSelector.select(List.of(jwt), diff, 25).selected()).singleElement()
                .satisfies(m -> assertThat(m.referencingLines()).hasSize(1));
    }

    @Test
    void noDiffOrNoFindingsSelectsNothing() {
        assertThat(CveImpactCandidateSelector.select(List.of(JACKSON), null, 25).isEmpty()).isTrue();
        assertThat(CveImpactCandidateSelector.select(List.of(), DIFF, 25).isEmpty()).isTrue();
    }
}
