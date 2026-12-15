package org.remus.giteabot.agent.tools.builtin.context;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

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
        assertThat(request.matchOptions()).containsExactly("--ignore-case");
        assertThat(request.filesOnly()).isTrue();
        assertThat(request.fixedString()).isTrue();
    }

    @Test
    void withExplicitPatternsEveryPositionalIsAPathAndThePatternsAreOred() {
        SearchRequest request = SearchRequest.parse(List.of("-e", "foo", "src", "--regexp=bar"));

        assertThat(request.patterns()).containsExactly("foo", "bar");
        assertThat(request.paths()).containsExactly("src");
    }

    @Test
    void severalFixedStringPatternsStayLiteralEach() {
        SearchRequest request = SearchRequest.parse(List.of("-F", "-e", "a.b", "-e", "c+d"));

        assertThat(request.patterns()).containsExactly("a.b", "c+d");
        assertThat(request.fixedString()).isTrue();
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

        assertThat(combined.matchOptions()).containsExactly("--ignore-case");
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
        assertThat(request.matchOptions()).isEmpty();
    }

    @Test
    void unsupportedFlagsFailWithTheSupportedList() {
        assertThatThrownBy(() -> SearchRequest.parse(List.of("-z", "x")))
                .hasMessageStartingWith("Unsupported flag -z.")
                .hasMessageContaining(SearchRequest.SEARCH_SUPPORTED_FLAGS);
        assertThatThrownBy(() -> SearchRequest.parse(List.of("--pre=cat", "x")))
                .hasMessageStartingWith("Unsupported option --pre.");
        assertThatThrownBy(() -> SearchRequest.parse(List.of("--search-zip", "x")))
                .hasMessageStartingWith("Unsupported option --search-zip.");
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
        SearchRequest request = SearchRequest.parse(Arrays.asList("", null, "x", " "));

        assertThat(request.patternText()).isEqualTo("x");
        assertThat(request.paths()).containsExactly(".");
    }

    @Test
    void nativeMatchFlagsPassThroughInOrderAsLongOptions() {
        SearchRequest request = SearchRequest.parse(List.of("-iwv", "-x", "--smart-case", "-s", "-P", "-o",
                "-t", "java", "--type-not=js", "x"));

        assertThat(request.matchOptions()).containsExactly("--ignore-case", "--word-regexp", "--invert-match",
                "--line-regexp", "--smart-case", "--case-sensitive", "--pcre2", "--only-matching",
                "--type", "java", "--type-not", "js");
    }

    @Test
    void countAndMaxCountAreParsedAndMaxCountIsClamped() {
        SearchRequest request = SearchRequest.parse(List.of("-c", "-m", "3", "x"));

        assertThat(request.count()).isTrue();
        assertThat(request.maxCount()).isEqualTo(3);
        assertThat(SearchRequest.parse(List.of("x")).maxCount()).isNull();
        assertThat(SearchRequest.parse(List.of("--max-count=99999", "x")).maxCount())
                .isEqualTo(SearchRequest.MAX_COUNT_LIMIT);
        assertThatThrownBy(() -> SearchRequest.parse(List.of("-m", "lots", "x")))
                .hasMessageStartingWith("-m needs a non-negative number, got 'lots'.");
    }

    @Test
    void aTypeMustBeAPlainTypeName() {
        assertThatThrownBy(() -> SearchRequest.parse(List.of("-t", "java;rm", "x")))
                .hasMessageStartingWith("-t needs a file type name such as java, got 'java;rm'.");
    }

    @Test
    void noIgnoreHasShortAndLongForms() {
        assertThat(SearchRequest.parse(List.of("needle")).noIgnore()).isFalse();
        assertThat(SearchRequest.parse(List.of("-u", "needle")).noIgnore()).isTrue();
        assertThat(SearchRequest.parse(List.of("-uu", "needle")).noIgnore()).isTrue();
        assertThat(SearchRequest.parse(List.of("--no-ignore", "needle")).noIgnore()).isTrue();
        assertThat(SearchRequest.parse(List.of("--unrestricted", "needle")).noIgnore()).isTrue();
    }
}
