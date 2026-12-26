package org.remus.giteabot.review.structured;

import org.junit.jupiter.api.Test;
import org.remus.giteabot.review.structured.model.CodeSuggestion;
import org.remus.giteabot.review.structured.model.DiffLine;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DiffLineLocatorTest {

    private static final String DIFF = """
            diff --git a/src/Old.java b/src/New.java
            similarity index 90%
            rename from src/Old.java
            rename to src/New.java
            --- a/src/Old.java
            +++ b/src/New.java
            @@ -10,5 +10,6 @@ class New {
                 int a = 1;
            --- a removed SQL comment
            +    int b = 2;
            +    int c = 3;
                 use(a);

                 return;
            @@ -40,2 +41,3 @@
                 int a = 1;
            +    close();
                 done();
            \\ No newline at end of file
            diff --git a/added.txt b/added.txt
            new file mode 100644
            --- /dev/null
            +++ b/added.txt
            @@ -0,0 +1,2 @@
            +first
            +second
            """;

    private final DiffLineLocator locator = DiffLineLocator.of(DIFF);

    @Test
    void takesTheLinesFromTheDiff() {
        CodeSuggestion suggestion = locator.locate("src/New.java",
                "    int b = 2;\n    int c = 3;\n", "    int b = 4;\n");

        assertThat(suggestion).isEqualTo(new CodeSuggestion("src/New.java", "src/Old.java", 11, 12, null,
                "    int b = 2;\n    int c = 3;", "    int b = 4;"));
        assertThat(suggestion.toDiff()).isEqualTo("-    int b = 2;\n-    int c = 3;\n+    int b = 4;\n");
    }

    @Test
    void aRangeEndingInAnUnchangedLineKnowsItsOldLine() {
        CodeSuggestion suggestion = locator.locate("src/New.java", "    int c = 3;\n    use(a);", "    use(c);");

        assertThat(suggestion.startLine()).isEqualTo(12);
        assertThat(suggestion.endLine()).isEqualTo(13);
        assertThat(suggestion.oldEndLine()).isEqualTo(12);
    }

    @Test
    void findsTheLastLineOfARangeThatTheDiffShows() {
        // Lines 14 and 15 are the last ones of the first hunk; 16 to 40 are not shown.
        assertThat(locator.lastShownLine("src/New.java", 12, 13))
                .contains(new DiffLine("src/New.java", "src/Old.java", 13, 12, 11));
        assertThat(locator.lastShownLine("src/New.java", 11, 30)).get()
                .extracting(DiffLine::number).isEqualTo(15);
        assertThat(locator.lastShownLine("src/New.java", 11, 11)).get()
                .extracting(DiffLine::oldNumber).isNull();
        assertThat(locator.lastShownLine("src/New.java", 20, 30)).isEmpty();
        assertThat(locator.lastShownLine("src/Old.java", 11, 11)).isEmpty();
    }

    @Test
    void findsTheFirstLineOfAFileThatTheDiffShows() {
        assertThat(locator.firstShownLine("src/New.java"))
                .contains(new DiffLine("src/New.java", "src/Old.java", 10, 10, 14));
        assertThat(locator.firstShownLine("added.txt"))
                .contains(new DiffLine("added.txt", "added.txt", 1, null, 5));
        assertThat(locator.firstShownLine("src/Unchanged.java")).isEmpty();
    }

    @Test
    void aFileThatWasOnlyRenamedHasItsFirstLineButADeletedOneHasNone() {
        DiffLineLocator diff = DiffLineLocator.of("""
                diff --git a/util.js b/format.js
                similarity index 100%
                rename from util.js
                rename to format.js
                diff --git a/gone.txt b/gone.txt
                deleted file mode 100644
                --- a/gone.txt
                +++ b/gone.txt
                @@ -1 +0,0 @@
                -gone
                """);

        assertThat(diff.firstShownLine("format.js")).contains(new DiffLine("format.js", "util.js", 1, 1, 0));
        assertThat(diff.firstShownLine("util.js")).isEmpty();
        assertThat(diff.firstShownLine("gone.txt")).isEmpty();
    }

    @Test
    void readsLaterHunksAndNewFiles() {
        assertThat(locator.locate("src/New.java", "    close();", "").startLine()).isEqualTo(42);

        CodeSuggestion added = locator.locate("added.txt", "second", "2nd");
        assertThat(added.oldPath()).isEqualTo("added.txt");
        assertThat(added.startLine()).isEqualTo(2);
    }

    @Test
    void keepsBlankLinesAtTheEnd() {
        CodeSuggestion suggestion = locator.locate("src/New.java", "    use(a);\n\n", "    use(b);\n\n");

        assertThat(suggestion.endLine()).isEqualTo(14);
        assertThat(suggestion.toDiff()).isEqualTo("-    use(a);\n-\n+    use(b);\n+\n");
    }

    @Test
    void refusesWhatItCannotLocateExactlyOnce() {
        assertRefused("src/New.java", "    int a = 1;", "x", "more than once");
        assertRefused("src/New.java", "int b = 2;", "x", "not found");
        assertRefused("src/New.java", "-- a removed SQL comment", "x", "not found");
        assertRefused("src/New.java", "    return;\n    int a = 1;", "x", "not found");
        assertRefused("src/Old.java", "    int b = 2;", "x", "not changed by this pull request");
        assertRefused("added.txt", "first", "first", "same as");
        assertRefused("added.txt", "\n", "x", "must hold the lines");
        assertRefused("added.txt", "first", "x\n".repeat(51), "at most 50 lines");
    }

    @Test
    void refusesWindowsLineEndings() {
        DiffLineLocator windows = DiffLineLocator.of("""
                diff --git a/a.txt b/a.txt
                --- a/a.txt
                +++ b/a.txt
                @@ -1 +1 @@
                -old\r
                +new\r
                """);

        assertThatThrownBy(() -> windows.locate("a.txt", "new", "newer")).hasMessageContaining("Windows");
    }

    @Test
    void withoutADiffNothingCanBeSuggested() {
        assertThatThrownBy(() -> DiffLineLocator.of(null).locate("a.txt", "new", "newer"))
                .isInstanceOf(InvalidReviewContentException.class);
    }

    private void assertRefused(String path, String oldText, String newText, String reason) {
        assertThatThrownBy(() -> locator.locate(path, oldText, newText))
                .isInstanceOf(InvalidReviewContentException.class).hasMessageContaining(reason);
    }
}
