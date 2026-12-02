package org.remus.giteabot.prworkflow.cveimpact;

import org.junit.jupiter.api.Test;
import org.remus.giteabot.prworkflow.cveimpact.model.ImpactDraft;
import org.remus.giteabot.prworkflow.cveimpact.model.OccurrenceView;
import org.remus.giteabot.prworkflow.cveimpact.model.PackagePresence;
import org.remus.giteabot.security.model.ImpactClassification;
import org.remus.giteabot.security.model.VulnerabilitySeverity;

import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

class CveImpactComparatorTest {

    private static long nextOccurrence = 1;

    private static OccurrenceView occurrence(long vulnerabilityId, Set<String> ids, String pkg, String version) {
        return occurrence(vulnerabilityId, ids, pkg, version, "package-lock.json");
    }

    private static OccurrenceView occurrence(long vulnerabilityId, Set<String> ids, String pkg, String version,
                                             String manifest) {
        return new OccurrenceView(nextOccurrence++, vulnerabilityId, ids, pkg, pkg, manifest, version,
                VulnerabilitySeverity.HIGH);
    }

    private static List<ImpactDraft> compare(List<OccurrenceView> base, List<OccurrenceView> head,
                                             PackagePresence presence) {
        return CveImpactComparator.compare(base, head, (occurrence, atLocation) -> presence);
    }

    @Test
    void lodashUpgradedToTheFixedVersionIsFixedByUpgrade() {
        OccurrenceView base = occurrence(1, Set.of("CVE-2021-23337"), "lodash", "4.17.20");

        List<ImpactDraft> drafts = compare(List.of(base), List.of(), PackagePresence.present(null));

        assertThat(drafts).singleElement().satisfies(d -> {
            assertThat(d.classification()).isEqualTo(ImpactClassification.FIXED_BY_UPGRADE);
            assertThat(d.baseOccurrenceId()).isEqualTo(base.occurrenceId());
            assertThat(d.headOccurrenceId()).isNull();
        });
    }

    @Test
    void aPackageGoneFromHeadIsFixedByRemoval() {
        OccurrenceView base = occurrence(2, Set.of("CVE-2022-1471"), "org.yaml:snakeyaml", "1.33", "pom.xml");

        List<ImpactDraft> drafts = compare(List.of(base), List.of(), PackagePresence.absent());

        assertThat(drafts).extracting(ImpactDraft::classification)
                .containsExactly(ImpactClassification.FIXED_BY_REMOVAL);
    }

    @Test
    void aNewFindingIsIntroducedByDependency() {
        OccurrenceView head = occurrence(3, Set.of("CVE-2024-38816"), "org.springframework:spring-webmvc", "6.1.10",
                "services/api/pom.xml");

        List<ImpactDraft> drafts = compare(List.of(), List.of(head), PackagePresence.unknown());

        assertThat(drafts).singleElement().satisfies(d -> {
            assertThat(d.classification()).isEqualTo(ImpactClassification.INTRODUCED_BY_DEPENDENCY);
            assertThat(d.headOccurrenceId()).isEqualTo(head.occurrenceId());
            assertThat(d.baseOccurrenceId()).isNull();
        });
    }

    @Test
    void aVersionChangeThatStaysVulnerableIsStillAffected() {
        OccurrenceView base = occurrence(4, Set.of("CVE-2021-44906"), "minimist", "1.2.0");
        OccurrenceView head = occurrence(4, Set.of("CVE-2021-44906"), "minimist", "1.2.5");

        List<ImpactDraft> drafts = compare(List.of(base), List.of(head), PackagePresence.unknown());

        assertThat(drafts).extracting(ImpactDraft::classification)
                .containsExactly(ImpactClassification.STILL_AFFECTED);
    }

    @Test
    void theSameFindingUnderItsCveAndItsGhsaIsUnchanged() {
        // Different catalogue rows (not merged yet), linked only by the alias sets.
        OccurrenceView base = occurrence(5, Set.of("CVE-2021-23337"), "lodash", "4.17.20");
        OccurrenceView head = occurrence(6, Set.of("GHSA-35jh-r3h4-6jhm", "CVE-2021-23337"), "lodash", "4.17.20");

        List<ImpactDraft> drafts = compare(List.of(base), List.of(head), PackagePresence.unknown());

        assertThat(drafts).extracting(ImpactDraft::classification)
                .containsExactly(ImpactClassification.UNCHANGED);
    }

    @Test
    void anotherHeadFindingOfThePackageProvesItIsStillPresent() {
        AtomicInteger lookups = new AtomicInteger();
        OccurrenceView fixedInHead = occurrence(7, Set.of("CVE-2021-23337"), "lodash", "4.17.20");
        OccurrenceView stillThere = occurrence(8, Set.of("CVE-2020-8203"), "lodash", "4.17.21");

        List<ImpactDraft> drafts = CveImpactComparator.compare(List.of(fixedInHead), List.of(stillThere),
                (occurrence, atLocation) -> {
                    lookups.incrementAndGet();
                    return PackagePresence.absent();
                });

        assertThat(lookups).hasValue(0);
        assertThat(drafts).extracting(ImpactDraft::classification).containsExactly(
                ImpactClassification.INTRODUCED_BY_DEPENDENCY, ImpactClassification.FIXED_BY_UPGRADE);
    }

    @Test
    void theSameVulnerabilityAtAnotherLocationIsNotAMatch() {
        OccurrenceView base = occurrence(9, Set.of("CVE-2021-23337"), "lodash", "4.17.20", "a/package-lock.json");
        OccurrenceView head = occurrence(9, Set.of("CVE-2021-23337"), "lodash", "4.17.20", "b/package-lock.json");

        List<ImpactDraft> drafts = compare(List.of(base), List.of(head), PackagePresence.absent());

        assertThat(drafts).extracting(ImpactDraft::classification).containsExactly(
                ImpactClassification.INTRODUCED_BY_DEPENDENCY, ImpactClassification.FIXED_BY_REMOVAL);
    }

    @Test
    void draftsAreOrderedByClassThenSeverity() {
        OccurrenceView low = new OccurrenceView(100L, 10L, Set.of("CVE-2020-0001"), "a", "a", "m", "1",
                VulnerabilitySeverity.LOW);
        OccurrenceView critical = new OccurrenceView(101L, 11L, Set.of("CVE-2020-0002"), "b", "b", "m", "1",
                VulnerabilitySeverity.CRITICAL);

        List<ImpactDraft> drafts = compare(List.of(), List.of(low, critical), PackagePresence.unknown());

        assertThat(drafts).extracting(ImpactDraft::headOccurrenceId).containsExactly(101L, 100L);
    }
}
