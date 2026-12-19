package org.remus.giteabot.security.ui.model;

import org.junit.jupiter.api.Test;
import org.remus.giteabot.security.model.VulnerabilitySeverity;

import java.time.Instant;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class SecurityFilterFormTest {

    @Test
    void defaultsCountOpenPullRequestsOfTheLastTwelveWeeksWithEveryFinding() {
        SecurityFilterForm filter = new SecurityFilterForm();
        assertThat(filter.includeClosed()).isFalse();
        assertThat(filter.minSeverity()).isNull();
        assertThat(filter.effectiveEcosystem()).isNull();
        assertThat(filter.effectiveQuery()).isNull();
        assertThat(filter.effectiveBranch()).isNull();
        SecurityFilterForm.Window window = filter.window(Instant.parse("2026-12-03T10:00:00Z"));
        assertThat(window.from()).isEqualTo(Instant.parse("2026-09-11T00:00:00Z"));
        assertThat(window.to()).isEqualTo(Instant.parse("2026-12-04T00:00:00Z"));
        assertThat(filter.scope()).isEqualTo("period=12w");
    }

    @Test
    void unknownValuesFallBackAndEveryValueSurvivesTheQueryString() {
        SecurityFilterForm filter = new SecurityFilterForm();
        filter.setBot(3L);
        filter.setProject("Acme/Web");
        filter.setBranch(" feature/x ");
        filter.setState("ALL");
        filter.setSeverity("High");
        filter.setEcosystem(" Maven ");
        filter.setQ("CVE-2026 & co");
        filter.setPage(4);
        assertThat(filter.repositoryScope().owner()).isEqualTo("acme");
        assertThat(filter.repositoryScope().repo()).isEqualTo("web");
        assertThat(filter.includeClosed()).isTrue();
        assertThat(filter.minSeverity()).isEqualTo(VulnerabilitySeverity.HIGH);
        assertThat(filter.effectiveEcosystem()).isEqualTo("maven");
        assertThat(filter.effectiveQuery()).isEqualTo("cve-2026 & co");
        assertThat(filter.with("page", 2)).isEqualTo("bot=3&project=Acme%2FWeb&branch=feature%2Fx&state=all"
                + "&period=12w&severity=high&ecosystem=maven&q=CVE-2026+%26+co&page=2&size=20");
        assertThat(filter.with(Map.of("branch", "main"))).contains("branch=main").doesNotContain("page=");

        filter.setSeverity("nonsense");
        filter.setState("nonsense");
        filter.setSize(5000);
        filter.setPage(-3);
        assertThat(filter.minSeverity()).isNull();
        assertThat(filter.includeClosed()).isFalse();
        assertThat(filter.effectiveSize()).isEqualTo(SecurityFilterForm.MAX_PAGE_SIZE);
        assertThat(filter.pageIndex()).isZero();
    }

    @Test
    void aCustomPeriodIsCappedAndASearchIsCut() {
        SecurityFilterForm filter = new SecurityFilterForm();
        filter.setPeriod("custom");
        filter.setFrom("2020-01-01");
        filter.setTo("2026-12-31");
        SecurityFilterForm.Window window = filter.window(Instant.parse("2026-12-03T10:00:00Z"));
        assertThat(window.to()).isEqualTo(Instant.parse("2027-01-01T00:00:00Z"));
        assertThat(window.from()).isEqualTo(Instant.parse("2024-12-31T00:00:00Z"));
        filter.setQ("x".repeat(500));
        assertThat(filter.effectiveQuery()).hasSize(SecurityFilterForm.MAX_QUERY_LENGTH);
    }
}
