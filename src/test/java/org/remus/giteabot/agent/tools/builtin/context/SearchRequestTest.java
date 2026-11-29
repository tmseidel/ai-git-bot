package org.remus.giteabot.agent.tools.builtin.context;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The ripgrep-style argument parsing of the search tool, without searching anything. */
class SearchRequestTest {

    @Test
    void firstPositionalIsThePatternAndTheRestArePaths() {
        SearchRequest request = SearchRequest.parse(List.of("needle", "src", "doc"));

        assertThat(request.patternText()).isEqualTo("needle");
        assertThat(request.paths()).containsExactly("src", "doc");
    }

    @Test
    void withoutAPathTheWholeWorkspaceIsSearched() {
        assertThat(SearchRequest.parse(List.of("needle")).paths()).containsExactly(".");
    }

    @Test
    void flagsMayComeBeforeBetweenAndAfterThePositionals() {
        SearchRequest request = SearchRequest.parse(List.of("-i", "needle", "-l", "src", "-F"));

        assertThat(request.patternText()).isEqualTo("needle");
        assertThat(request.paths()).containsExactly("src");
        assertThat(request.caseInsensitive()).isTrue();
        assertThat(request.regexFlags()).isEqualTo(Pattern.CASE_INSENSITIVE);
        assertThat(request.filesOnly()).isTrue();
        assertThat(request.fixedString()).isTrue();
    }

    @Test
    void withExplicitPatternsEveryPositionalIsAPathAndThePatternsAreOred() {
        SearchRequest request = SearchRequest.parse(List.of("-e", "foo", "src", "--regexp=bar"));

        assertThat(request.patternText()).isEqualTo("(?:foo)|(?:bar)");
        assertThat(request.paths()).containsExactly("src");
    }

    @Test
    void severalFixedStringPatternsAreQuotedOnceIntoOneRegex() {
        SearchRequest request = SearchRequest.parse(List.of("-F", "-e", "a.b", "-e", "c+d"));

        assertThat(request.patternText()).isEqualTo(Pattern.quote("a.b") + "|" + Pattern.quote("c+d"));
        assertThat(request.fixedString()).isFalse();
    }

    @Test
    void filesModeTakesNoPattern() {
        SearchRequest request = SearchRequest.parse(List.of("--files", "src", "-g", "*.java"));

        assertThat(request.listFiles()).isTrue();
        assertThat(request.patternText()).isNull();
        assertThat(request.paths()).containsExactly("src");
        assertThat(request.includeGlobs()).containsExactly("*.java");
    }

    @Test
    void specificContextWinsOverGeneralContextWhateverTheOrder() {
        SearchRequest request = SearchRequest.parse(List.of("-A", "0", "-C", "3", "x"));

        assertThat(request.linesAfter()).isZero();
        assertThat(request.linesBefore()).isEqualTo(3);
    }

    @Test
    void contextAndDepthAreClamped() {
        SearchRequest request = SearchRequest.parse(List.of("-C", "99999", "--max-depth=500", "x"));

        assertThat(request.linesBefore()).isEqualTo(SearchRequest.MAX_SEARCH_CONTEXT_LINES);
        assertThat(request.linesAfter()).isEqualTo(SearchRequest.MAX_SEARCH_CONTEXT_LINES);
        assertThat(request.maxDepth()).isEqualTo(SearchRequest.MAX_SEARCH_DEPTH);
    }

    @Test
    void valueFlagsTakeTheirValueInlineOrFromTheNextArgument() {
        SearchRequest inline = SearchRequest.parse(List.of("-C3", "-d1", "x"));
        SearchRequest separate = SearchRequest.parse(List.of("-C", "3", "--max-depth", "1", "x"));

        assertThat(inline.linesBefore()).isEqualTo(3);
        assertThat(inline.maxDepth()).isEqualTo(1);
        assertThat(separate.linesBefore()).isEqualTo(3);
        assertThat(separate.maxDepth()).isEqualTo(1);
    }

    @Test
    void aValueFlagInACombinedClusterTakesTheNextArgument() {
        SearchRequest combined = SearchRequest.parse(List.of("-ig", "*.java", "hello"));
        SearchRequest grepInclude = SearchRequest.parse(List.of("--include", "*.txt", "hello"));

        assertThat(combined.caseInsensitive()).isTrue();
        assertThat(combined.includeGlobs()).containsExactly("*.java");
        assertThat(combined.patternText()).isEqualTo("hello");
        assertThat(grepInclude.includeGlobs()).containsExactly("*.txt");
        assertThat(grepInclude.patternText()).isEqualTo("hello");
    }

    @Test
    void doubleDashEndsTheFlags() {
        SearchRequest request = SearchRequest.parse(List.of("--", "-v", "src"));

        assertThat(request.patternText()).isEqualTo("-v");
        assertThat(request.paths()).containsExactly("src");
    }

    @Test
    void anArgumentThatIsNoOptionNameIsThePattern() {
        assertThat(SearchRequest.parse(List.of("--depth|shallow")).patternText()).isEqualTo("--depth|shallow");
        assertThat(SearchRequest.parse(List.of("->")).patternText()).isEqualTo("->");
    }

    @Test
    void noOpFlagsAreAcceptedWithoutEffect() {
        SearchRequest request = SearchRequest.parse(List.of("-rnHE", "--no-heading", "--color=never", "x"));

        assertThat(request.patternText()).isEqualTo("x");
        assertThat(request.caseInsensitive()).isFalse();
    }

    @Test
    void unsupportedFlagsFailWithTheSupportedList() {
        assertThatThrownBy(() -> SearchRequest.parse(List.of("-v", "x")))
                .hasMessageStartingWith("Unsupported flag -v.")
                .hasMessageContaining(SearchRequest.SEARCH_SUPPORTED_FLAGS);
        assertThatThrownBy(() -> SearchRequest.parse(List.of("--word-regexp", "x")))
                .hasMessageStartingWith("Unsupported option --word-regexp.");
    }

    @Test
    void malformedValuesFail() {
        assertThatThrownBy(() -> SearchRequest.parse(List.of("x", "-C")))
                .hasMessageStartingWith("Flag -C needs a value.");
        assertThatThrownBy(() -> SearchRequest.parse(List.of("-A", "x", "y")))
                .hasMessageStartingWith("-A needs a number of lines, got 'x'.");
        assertThatThrownBy(() -> SearchRequest.parse(List.of("-e", " ")))
                .hasMessageStartingWith("Flag -e needs a non-empty value.");
        assertThatThrownBy(() -> SearchRequest.parse(List.of("-g=*.java", "x")))
                .hasMessageStartingWith("Cannot read '-g=*.java' as flags");
        assertThatThrownBy(() -> SearchRequest.parse(List.of("-g*.java", "x")))
                .hasMessageStartingWith("Cannot read '-g*.java' as flags");
        assertThatThrownBy(() -> SearchRequest.parse(List.of("-A2 \"name: Foo\"")))
                .hasMessageContaining("holds a flag and its value in one element");
    }

    @Test
    void blankAndNullArgumentsAreSkipped() {
        SearchRequest request = SearchRequest.parse(java.util.Arrays.asList("", null, "x", " "));

        assertThat(request.patternText()).isEqualTo("x");
        assertThat(request.paths()).containsExactly(".");
    }
}
