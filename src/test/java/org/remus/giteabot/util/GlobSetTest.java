package org.remus.giteabot.util;

import org.remus.giteabot.util.GlobSet;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** List semantics; the syntax of a single pattern is covered by {@link GlobsTest}. */
class GlobSetTest {

    @Test
    void noPatternsSelectNothing() {
        assertThat(GlobSet.of(List.of()).isEmpty()).isTrue();
        assertThat(GlobSet.of(List.of()).matches("anything.txt")).isFalse();
        assertThat(GlobSet.of(null).matches("anything.txt")).isFalse();
    }

    @Test
    void blankPatternsAreSkipped() {
        assertThat(GlobSet.of(Arrays.asList(" ", null, "")).isEmpty()).isTrue();
        assertThat(GlobSet.of(List.of("", "*.md")).patterns()).containsExactly("*.md");
    }

    @Test
    void lastMatchingPatternDecides() {
        GlobSet globs = GlobSet.of(List.of("*.java", "*.kt", "!**/test/**"));

        assertThat(globs.matches("src/main/App.java")).isTrue();
        assertThat(globs.matches("src/main/App.kt")).isTrue();
        assertThat(globs.matches("src/main/App.md")).isFalse();
        assertThat(globs.matches("src/test/AppTest.java")).isFalse();

        // a later include wins over an earlier exclude, as in .gitignore and rg -g
        assertThat(GlobSet.of(List.of("!**/test/**", "*Test.java")).matches("src/test/AppTest.java")).isTrue();
    }

    @Test
    void onlyExclusionsSelectNothing() {
        // as in .gitignore: "!" only takes out what an earlier pattern selected
        GlobSet globs = GlobSet.of(List.of("!*.md"));

        assertThat(globs.matches("src/App.java")).isFalse();
        assertThat(globs.matches("doc/README.md")).isFalse();
    }

    @Test
    void caseInsensitiveFoldsBothSides() {
        assertThat(GlobSet.of(List.of("*.java"), true).matches("src/App.JAVA")).isTrue();
        assertThat(GlobSet.of(List.of("src/*.java"), true).matches("SRC/App.java")).isTrue();
    }

    @Test
    void ofRejectsAnInvalidPattern() {
        assertThatThrownBy(() -> GlobSet.of(List.of("*.java", "[a")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("[a");
    }

    @Test
    void ofValidDropsAndReportsInvalidPatterns() {
        List<String> problems = new ArrayList<>();

        GlobSet globs = GlobSet.ofValid(List.of("*.java", "[oops", "!src/test/**"), problems::add);

        assertThat(globs.patterns()).containsExactly("*.java", "!src/test/**");
        assertThat(problems).singleElement().asString().contains("[oops");
        assertThat(globs.matches("src/main/A.java")).isTrue();
        assertThat(globs.matches("src/test/A.java")).isFalse();
    }

    @Test
    void aNullPathIsNotSelected() {
        assertThat(GlobSet.of(List.of("**")).matches(null)).isFalse();
    }
}
