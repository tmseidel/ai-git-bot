package org.remus.giteabot.util;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class GlobsTest {

    @Test
    void toRegex_supportsDoubleStarSlashBracesAndLiteralStrays() {
        String anyDepth = Globs.toRegex("**/*.java");
        assertThat("A.java").matches(anyDepth);
        assertThat("src/main/A.java").matches(anyDepth);
        assertThat("A.kt").doesNotMatch(anyDepth);

        assertThat("a.kt").matches(Globs.toRegex("*.{java,kt}"));
        assertThat("x.txt").matches(Globs.toRegex("{x}.txt"));
        assertThat("a,b}").matches(Globs.toRegex("a,b}"));
        // an unclosed brace still compiles and matches its alternatives
        assertThat("ab").matches(Globs.toRegex("a{b,c"));
    }

    @Test
    void toRegex_quotesRegexCharactersAndMatchesOneCharacterForQuestionMark() {
        assertThat("a.b").matches(Globs.toRegex("a.b"));
        assertThat("axb").doesNotMatch(Globs.toRegex("a.b"));
        assertThat("a1").matches(Globs.toRegex("a?"));
        assertThat("a12").doesNotMatch(Globs.toRegex("a?"));
    }

    @Test
    void matches_globWithoutSlashIsMatchedAgainstTheFileName() {
        assertThat(Globs.matches("src/main/App.java", "*.java", false)).isTrue();
        assertThat(Globs.matches("src/main/App.java", "App.*", false)).isTrue();
        assertThat(Globs.matches("src/main/App.java", "main", false)).isFalse();
    }

    @Test
    void matches_globWithSlashIsMatchedAgainstTheWholePath() {
        assertThat(Globs.matches("src/main/App.java", "src/**/*.java", false)).isTrue();
        assertThat(Globs.matches("src/main/App.java", "test/**", false)).isFalse();
        assertThat(Globs.matches("src\\main\\App.java", "src/main/*.java", false)).isTrue();
    }

    @Test
    void matches_caseInsensitiveFoldsBothSides() {
        assertThat(Globs.matches("src/App.JAVA", "*.java", false)).isFalse();
        assertThat(Globs.matches("src/App.JAVA", "*.java", true)).isTrue();
    }

    @Test
    void matchesAny_noGlobsMatchesEverything() {
        assertThat(Globs.matchesAny("anything.txt", List.of(), false)).isTrue();
        assertThat(Globs.matchesAny("anything.txt", null, false)).isTrue();
    }

    @Test
    void matchesAny_needsOneIncludeAndNoExclude() {
        List<String> globs = List.of("*.java", "*.kt", "!**/test/**");

        assertThat(Globs.matchesAny("src/main/App.java", globs, false)).isTrue();
        assertThat(Globs.matchesAny("src/main/App.kt", globs, false)).isTrue();
        assertThat(Globs.matchesAny("src/main/App.md", globs, false)).isFalse();
        assertThat(Globs.matchesAny("src/test/AppTest.java", globs, false)).isFalse();
    }

    @Test
    void matchesAny_onlyExcludesMatchesEverythingElse() {
        List<String> globs = List.of("!*.md");

        assertThat(Globs.matchesAny("src/App.java", globs, false)).isTrue();
        assertThat(Globs.matchesAny("README.md", globs, false)).isFalse();
    }

    @Test
    void parsePatterns_splitsOnCommasAndNewlinesTrimsAndDropsBlanks() {
        assertThat(Globs.parsePatterns(" *.lock , package-lock.json ,, *.min.js "))
                .containsExactly("*.lock", "package-lock.json", "*.min.js");
        assertThat(Globs.parsePatterns("README.md, README.*.md\r\n doc/**/*.md \n"))
                .containsExactly("README.md", "README.*.md", "doc/**/*.md");
        assertThat(Globs.parsePatterns(null)).isEmpty();
        assertThat(Globs.parsePatterns("   ")).isEmpty();
    }
}
