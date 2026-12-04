package org.remus.giteabot.util;

import org.remus.giteabot.util.GlobSet;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class GlobsTest {

    @ParameterizedTest(name = "{0} ~ {1} -> {2}")
    @CsvSource(delimiter = '|', textBlock = """
            # no slash: matches at any depth
            *.java                | App.java                 | true
            *.java                | src/main/App.java        | true
            *.java                | src/main/App.kt          | false
            App.*                 | src/main/App.java        | true
            main                  | src/main/App.java        | false
            README.md             | doc/README.md            | true
            # a leading or inner slash anchors at the root
            /README.md            | README.md                | true
            /README.md            | doc/README.md            | false
            src/*.java            | src/App.java             | true
            src/*.java            | lib/src/App.java         | false
            # * and ? never cross a slash
            src/*.java            | src/main/App.java        | false
            doc/*                 | doc/sub/a.md             | false
            a?c                   | abc                      | true
            a?c                   | a/c                      | false
            # ** as a whole segment
            **                    | any/thing/at/all.txt     | true
            **/*.java             | App.java                 | true
            **/*.java             | src/main/App.java        | true
            src/**                | src/main/App.java        | true
            src/**                | src                      | false
            src/**/*.java         | src/App.java             | true
            src/**/*.java         | src/a/b/App.java         | true
            **/generated/**       | generated/A.java         | true
            **/generated/**       | a/generated/b/A.java     | true
            # ** inside a segment is a plain *
            src**                 | src/App.java             | false
            a**b                  | axxb                     | true
            # trailing slash: everything below that directory, at any depth unless anchored
            build/                | build/out.jar            | true
            build/                | sub/build/out.jar        | true
            build/                | build                    | false
            /build/               | sub/build/out.jar        | false
            # character classes
            [abc].txt             | b.txt                    | true
            [a-c].txt             | d.txt                    | false
            [!a-c].txt            | d.txt                    | true
            [^a-c].txt            | a.txt                    | false
            a[!x]b                | a/b                      | false
            # alternatives
            *.{java,kt}           | src/App.kt               | true
            *.{java,kt}           | src/App.md               | false
            {src,test}/**         | test/A.java              | true
            # escapes and regex characters are literal
            \\*.txt               | *.txt                    | true
            \\*.txt               | a.txt                    | false
            a.b                   | axb                      | false
            a+(b)$                | a+(b)$                   | true
            # paths are normalized
            src/main/*.java       | src\\main\\App.java      | true
            src/*.java            | ./src/App.java           | true
            # case-sensitive
            *.java                | src/App.JAVA             | false
            """)
    void matches_followsTheGitignorePatternFormat(String pattern, String path, boolean expected) {
        assertThat(GlobSet.of(List.of(pattern)).matches(path)).isEqualTo(expected);
    }

    @Test
    void validate_rejectsMalformedPatternsWithAReason() {
        for (String pattern : List.of("[abc", "a{b,c", "a}b", "{a,{b,c}}", "a\\", "[[:alpha:]]", "/", "  ", "!")) {
            assertThatThrownBy(() -> Globs.validate(pattern))
                    .as(pattern)
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("glob");
        }
        Globs.validate("!src/**");
        Globs.validate("\\{literal\\}");
    }

    @Test
    void splitList_splitsOnCommasAndNewlinesOutsideBraces() {
        assertThat(Globs.splitList(" *.lock , package-lock.json ,, *.min.js "))
                .containsExactly("*.lock", "package-lock.json", "*.min.js");
        assertThat(Globs.splitList("README.md, README.*.md\r\n doc/**/*.md \n"))
                .containsExactly("README.md", "README.*.md", "doc/**/*.md");
        assertThat(Globs.splitList("*.{java,kt}, docs/**"))
                .containsExactly("*.{java,kt}", "docs/**");
        assertThat(Globs.splitList(null)).isEmpty();
        assertThat(Globs.splitList("   ")).isEmpty();
    }

    @Test
    void splitList_honoursEscapes() {
        assertThat(Globs.splitList("doc/\\{draft\\}/*.md, docs/**"))
                .containsExactly("doc/\\{draft\\}/*.md", "docs/**");
        assertThat(Globs.splitList("\\}, docs/**")).containsExactly("\\}", "docs/**");
        // an escaped comma is part of the pattern, and a literal comma in a glob
        assertThat(Globs.splitList("a\\,b.txt, docs/**")).containsExactly("a,b.txt", "docs/**");
        assertThat(GlobSet.of(Globs.splitList("a\\,b.txt")).matches("a,b.txt")).isTrue();
        // inside {...} the escape stays for the pattern
        assertThat(Globs.splitList("{a\\,b,c}.txt")).containsExactly("{a\\,b,c}.txt");
        assertThat(GlobSet.of(Globs.splitList("{a\\,b,c}.txt")).matches("a,b.txt")).isTrue();
    }
}
