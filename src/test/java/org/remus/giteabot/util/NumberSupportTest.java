package org.remus.giteabot.util;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class NumberSupportTest {

    @Test
    void toLong_acceptsOnlyNumbers() {
        assertThat(NumberSupport.toLong(42)).isEqualTo(42L);
        assertThat(NumberSupport.toLong(42L)).isEqualTo(42L);
        assertThat(NumberSupport.toLong(4.9d)).isEqualTo(4L);
        assertThat(NumberSupport.toLong("42")).isNull();
        assertThat(NumberSupport.toLong(null)).isNull();
    }

    @Test
    void toInt_parsesNumbersAndNumericTextAndFallsBackOtherwise() {
        assertThat(NumberSupport.toInt(7, -1)).isEqualTo(7);
        assertThat(NumberSupport.toInt(7.0d, -1)).isEqualTo(7);
        assertThat(NumberSupport.toInt(" 12 ", -1)).isEqualTo(12);
        assertThat(NumberSupport.toInt("twelve", -1)).isEqualTo(-1);
        assertThat(NumberSupport.toInt(null, -1)).isEqualTo(-1);
    }

    @Test
    void toInt_fallsBackForFractionsAndOutOfRangeValuesWhetherNumberOrText() {
        assertThat(NumberSupport.toInt(2.9d, -1)).isEqualTo(-1);
        assertThat(NumberSupport.toInt(2.5f, -1)).isEqualTo(-1);
        assertThat(NumberSupport.toInt("3.5", -1)).isEqualTo(-1);
        assertThat(NumberSupport.toInt(3_000_000_000L, -1)).isEqualTo(-1);
        assertThat(NumberSupport.toInt("3000000000", -1)).isEqualTo(-1);
        assertThat(NumberSupport.toInt(3.0e9d, -1)).isEqualTo(-1);
        assertThat(NumberSupport.toInt(Double.NaN, -1)).isEqualTo(-1);
        assertThat(NumberSupport.toInt(Double.POSITIVE_INFINITY, -1)).isEqualTo(-1);
        assertThat(NumberSupport.toInt((long) Integer.MIN_VALUE, -1)).isEqualTo(Integer.MIN_VALUE);
    }

    @Test
    void isIntegerAndIsDigits() {
        assertThat(NumberSupport.isInteger("-3")).isTrue();
        assertThat(NumberSupport.isInteger("3.0")).isFalse();
        assertThat(NumberSupport.isDigits("0042")).isTrue();
        assertThat(NumberSupport.isDigits("-3")).isFalse();
        assertThat(NumberSupport.isDigits(null)).isFalse();
    }

    @Test
    void toInteger_convertsNumbersAndReturnsNullForAnythingElse() {
        assertThat(NumberSupport.toInteger(7L)).isEqualTo(7);
        assertThat(NumberSupport.toInteger(7.9)).isEqualTo(7);
        assertThat(NumberSupport.toInteger("7")).isNull();
        assertThat(NumberSupport.toInteger(null)).isNull();
    }
}
