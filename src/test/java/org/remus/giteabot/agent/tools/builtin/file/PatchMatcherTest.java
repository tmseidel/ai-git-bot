package org.remus.giteabot.agent.tools.builtin.file;

import org.junit.jupiter.api.Test;
import org.remus.giteabot.agent.tools.builtin.file.PatchMatcher.Attempt;
import org.remus.giteabot.agent.tools.builtin.file.PatchMatcher.MatchTier;
import org.remus.giteabot.agent.tools.builtin.file.PatchMatcher.Status;

import static org.assertj.core.api.Assertions.assertThat;

/** The matching levels of {@code patch-file}, without the file I/O around them. */
class PatchMatcherTest {

    @Test
    void exactMatchIsReplaced() {
        Attempt attempt = PatchMatcher.tryPatch("int x = 1;\n", "x = 1", "x = 2");

        assertThat(attempt.status()).isEqualTo(Status.OK);
        assertThat(attempt.matchTier()).isEqualTo(MatchTier.EXACT);
        assertThat(attempt.newContent()).isEqualTo("int x = 2;\n");
    }

    @Test
    void severalExactMatchesAreAmbiguous() {
        Attempt attempt = PatchMatcher.tryPatch("a = 1;\nb = 1;\nc = 1;\n", "= 1;", "= 2;");

        assertThat(attempt.status()).isEqualTo(Status.AMBIGUOUS);
        assertThat(attempt.occurrences()).isEqualTo(3);
        assertThat(attempt.newContent()).isNull();
    }

    @Test
    void anIdenticalReplacementIsNoChange() {
        assertThat(PatchMatcher.tryPatch("int x = 1;", "x = 1", "x = 1").status()).isEqualTo(Status.NO_CHANGE);
    }

    @Test
    void lfSearchInACrlfFileMatchesAndKeepsCrlf() {
        Attempt attempt = PatchMatcher.tryPatch("a\r\nint x = 1;\r\nb\r\n", "int x = 1;\n", "int x = 2;\n");

        assertThat(attempt.status()).isEqualTo(Status.OK);
        assertThat(attempt.matchTier()).isEqualTo(MatchTier.NORMALIZED_LINE_ENDINGS);
        assertThat(attempt.newContent()).isEqualTo("a\r\nint x = 2;\r\nb\r\n");
    }

    @Test
    void crlfSearchInAnLfFileMatchesAndKeepsLf() {
        Attempt attempt = PatchMatcher.tryPatch("a\nint x = 1;\nb\n", "a\r\nint x = 1;", "a\r\nint x = 2;");

        assertThat(attempt.matchTier()).isEqualTo(MatchTier.NORMALIZED_LINE_ENDINGS);
        assertThat(attempt.newContent()).isEqualTo("a\nint x = 2;\nb\n");
    }

    @Test
    void trailingAndInteriorWhitespaceDifferencesMatchLineByLine() {
        Attempt attempt = PatchMatcher.tryPatch("class   A {\n    int x = 1;   \n}\n",
                "class A {\n    int x = 1;\n", "class A {\n    int x = 2;\n");

        assertThat(attempt.status()).isEqualTo(Status.OK);
        assertThat(attempt.matchTier()).isEqualTo(MatchTier.WHITESPACE_TOLERANT);
        // the matched lines are replaced with the replacement as given
        assertThat(attempt.newContent()).isEqualTo("class A {\n    int x = 2;\n}\n");
    }

    @Test
    void whitespaceTolerantMatchInSeveralPlacesIsAmbiguous() {
        // neither line contains "x = 1" verbatim, both do once whitespace runs are collapsed
        Attempt attempt = PatchMatcher.tryPatch("x  = 1\ny\nx\t= 1\n", "x = 1", "x = 2");

        assertThat(attempt.status()).isEqualTo(Status.AMBIGUOUS);
        assertThat(attempt.occurrences()).isEqualTo(2);
    }

    @Test
    void noMatchAtAnyLevelIsNotFound() {
        assertThat(PatchMatcher.tryPatch("int x = 1;\n", "int y = 1;", "int y = 2;").status())
                .isEqualTo(Status.NOT_FOUND);
    }

    @Test
    void aSearchOfOnlyLineBreaksIsNotFound() {
        assertThat(PatchMatcher.tryPatch("a\r\nb", "\n\n", "x").status()).isEqualTo(Status.NOT_FOUND);
    }
}
