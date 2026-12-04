package org.remus.giteabot.reviewquality;

import org.junit.jupiter.api.Test;
import org.remus.giteabot.reviewquality.model.ReviewQualityViews.Sparkline;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** The sparkline geometry of the table cells. */
class ReviewQualityChartsTest {

    @Test
    void aSparklineSpansTheBucketsAndTheValueRange() {
        // Buckets 0..2 across the width; the highest value at the top (y = 2), the lowest at the bottom.
        Sparkline line = ReviewQualityCharts.sparkline(List.of(new double[]{0, 4}, new double[]{2, 2}), 3);
        assertThat(line).isNotNull();
        assertThat(line.points()).isEqualTo("0.0,2.0 90.0,20.0");
        assertThat(line.falling()).isTrue();
        assertThat(ReviewQualityCharts.sparkline(List.of(new double[]{0, 4}), 3)).as("one point is no line").isNull();
    }
}
