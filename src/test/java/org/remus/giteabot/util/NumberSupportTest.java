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
        assertThat(NumberSupport.toInt(7.8d, -1)).isEqualTo(7);
        assertThat(NumberSupport.toInt(" 12 ", -1)).isEqualTo(12);
        assertThat(NumberSupport.toInt("twelve", -1)).isEqualTo(-1);
        assertThat(NumberSupport.toInt(null, -1)).isEqualTo(-1);
    }

    @Test
    void isIntegerAndIsDigits() {
        assertThat(NumberSupport.isInteger("-3")).isTrue();
        assertThat(NumberSupport.isInteger("3.0")).isFalse();
        assertThat(NumberSupport.isDigits("0042")).isTrue();
        assertThat(NumberSupport.isDigits("-3")).isFalse();
        assertThat(NumberSupport.isDigits(null)).isFalse();
    }
}
