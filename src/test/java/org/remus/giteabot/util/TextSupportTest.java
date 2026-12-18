package org.remus.giteabot.util;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class TextSupportTest {

    private static final String GRINNING = "\uD83D\uDE00";

    @Test
    void cutAtCodePoint_neverSplitsASurrogatePair() {
        assertThat(TextSupport.cutAtCodePoint("ab" + GRINNING, 3)).isEqualTo("ab");
        assertThat(TextSupport.cutAtCodePoint("abc", 5)).isEqualTo("abc");
        assertThat(TextSupport.cutAtCodePoint(null, 5)).isEmpty();
        assertThat(TextSupport.cutAtCodePoint("abc", 0)).isEmpty();
    }

    @Test
    void truncate_keepsShortValuesAndAppendsTheMarkerAfterTheBudget() {
        assertThat(TextSupport.truncate("abc", 3, "…")).isEqualTo("abc");
        assertThat(TextSupport.truncate("abcdef", 3, "\n…(truncated)")).isEqualTo("abc\n…(truncated)");
        assertThat(TextSupport.truncate("abcdef", 3)).isEqualTo("abc");
        assertThat(TextSupport.abbreviate("abcdef", 3)).isEqualTo("abc…");
        assertThat(TextSupport.truncate(null, 3, "…")).isNull();
        assertThat(TextSupport.abbreviate(null, 3)).isNull();
    }

    @Test
    void truncate_cutsAtACodePointBoundary() {
        assertThat(TextSupport.abbreviate("ab" + GRINNING + "cd", 3)).isEqualTo("ab…");
    }

    @Test
    void fitWithin_countsTheMarkerAgainstTheBudget() {
        assertThat(TextSupport.fitWithin("abc", 10, "...")).isEqualTo("abc");
        assertThat(TextSupport.fitWithin("abcdefghij", 10, "...")).isEqualTo("abcdefghij");
        String cut = TextSupport.fitWithin("abcdefghijk", 8, "...");
        assertThat(cut).isEqualTo("abcde...").hasSize(8);
        assertThat(TextSupport.fitWithin(null, 8, "...")).isNull();
    }

    @Test
    void collapseWhitespace_foldsRunsAndStripsTheEnds() {
        assertThat(TextSupport.collapseWhitespace("  a \n\t b  c\r\n")).isEqualTo("a b c");
        assertThat(TextSupport.collapseWhitespace(null)).isEmpty();
    }

    @Test
    void isBlankAndNullToEmpty_treatNullAsEmpty() {
        assertThat(TextSupport.isBlank(null)).isTrue();
        assertThat(TextSupport.isBlank(" \t")).isTrue();
        assertThat(TextSupport.isBlank(" x ")).isFalse();
        assertThat(TextSupport.nullToEmpty(null)).isEmpty();
        assertThat(TextSupport.nullToEmpty("x")).isEqualTo("x");
    }

    @Test
    void blankToNull_stripsAndTurnsBlankIntoNull() {
        assertThat(TextSupport.blankToNull(null)).isNull();
        assertThat(TextSupport.blankToNull(" \t")).isNull();
        assertThat(TextSupport.blankToNull(" owner/repo ")).isEqualTo("owner/repo");
    }

    @Test
    void firstLine_isTheFirstNonBlankLineStripped() {
        assertThat(TextSupport.firstLine("\n  boom \r\nat line 2")).isEqualTo("boom");
        assertThat(TextSupport.firstLine("single")).isEqualTo("single");
        assertThat(TextSupport.firstLine(" \n\t")).isNull();
        assertThat(TextSupport.firstLine(null)).isNull();
    }
}
