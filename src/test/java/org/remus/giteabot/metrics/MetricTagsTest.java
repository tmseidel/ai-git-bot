package org.remus.giteabot.metrics;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class MetricTagsTest {

    @Test
    void normalise_trimsLowerCasesAndNamesMissingValues() {
        assertThat(MetricTags.normalise(" OpenAI ")).isEqualTo("openai");
        assertThat(MetricTags.normalise(null)).isEqualTo(MetricTags.UNKNOWN);
        assertThat(MetricTags.normalise("  ")).isEqualTo(MetricTags.UNKNOWN);
    }
}
