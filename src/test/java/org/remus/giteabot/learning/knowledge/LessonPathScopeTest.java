package org.remus.giteabot.learning.knowledge;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LessonPathScopeTest {

    @Test
    void patternsAreNormalizedAndDeduplicated() {
        assertThat(LessonPathScope.parse(" ./src/main/** ,docs/*.md src/main/**"))
                .containsExactly("src/main/**", "docs/*.md");
    }

    @Test
    void doubleStarAloneMeansTheWholeRepository() {
        assertThat(LessonPathScope.parse("**")).isEmpty();
        assertThat(LessonPathScope.serialize(List.of())).isNull();
        assertThat(LessonPathScope.deserialize(null)).isEmpty();
    }

    @Test
    void storedFormRoundTrips() {
        List<String> patterns = List.of("src/**", "pom.xml");
        assertThat(LessonPathScope.deserialize(LessonPathScope.serialize(patterns)))
                .isEqualTo(patterns);
    }

    @Test
    void aLeadingSlashAnchorsAtTheRootAndBracesSurviveTheSplit() {
        assertThat(LessonPathScope.parse("/pom.xml, src/**/*.{java,kt}"))
                .containsExactly("/pom.xml", "src/**/*.{java,kt}");
    }

    @Test
    void coversMatchesThePatternsAndAnEmptyScopeCoversEverything() {
        assertThat(LessonPathScope.covers(List.of("src/**")).test("src/A.java")).isTrue();
        assertThat(LessonPathScope.covers(List.of("src/**")).test("doc/A.md")).isFalse();
        assertThat(LessonPathScope.covers(List.of()).test("anything")).isTrue();
        assertThat(LessonPathScope.covers(List.of("src/**")).test(null)).isFalse();
        // a stored pattern that no longer validates matches nothing instead of failing the review
        assertThat(LessonPathScope.covers(List.of("[broken")).test("x")).isFalse();
    }

    @Test
    void patternsThatLeaveTheRepositoryOrCannotMatchAreRefused() {
        for (String bad : List.of("../x", "src/../../x", "//abs/**", "/../x", "C:/x", "src\\x", "[a-", "a{b", "")) {
            assertThatThrownBy(() -> LessonPathScope.parse(bad))
                    .as(bad).isInstanceOf(LessonRejectedException.class);
        }
        assertThatThrownBy(() -> LessonPathScope.parse("x".repeat(LessonPathScope.MAX_PATTERN_CHARS + 1)))
                .isInstanceOf(LessonRejectedException.class);
    }

    @Test
    void theNumberOfPatternsIsBounded() {
        StringBuilder many = new StringBuilder();
        for (int i = 0; i <= LessonPathScope.MAX_PATTERNS; i++) {
            many.append("dir").append(i).append("/** ");
        }
        assertThatThrownBy(() -> LessonPathScope.parse(many.toString()))
                .isInstanceOf(LessonRejectedException.class);
    }

    @Test
    void wideningIsDetected() {
        assertThat(LessonPathScope.expands(List.of("src/**"), List.of())).isTrue();
        assertThat(LessonPathScope.expands(List.of("src/a/**"), List.of("src/a/**", "src/b/**")))
                .isTrue();
        assertThat(LessonPathScope.expands(List.of(), List.of("src/**"))).isFalse();
        assertThat(LessonPathScope.expands(List.of("src/a/**", "src/b/**"), List.of("src/a/**")))
                .isFalse();
    }
}
