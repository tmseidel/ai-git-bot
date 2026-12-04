package org.remus.giteabot.reviewquality;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** The hot spots of the Categories tab. */
class TopicsTabTest {

    @Test
    void hotSpotsGroupByTheFirstDirectories() {
        assertThat(TopicsTab.directory("src/main/java/shop/order/Order.java", 4)).isEqualTo("src/main/java/shop/");
        assertThat(TopicsTab.directory("./src/Order.java", 4)).isEqualTo("src/");
        assertThat(TopicsTab.directory("Order.java", 4)).isEqualTo("/");
        assertThat(TopicsTab.directory(null, 4)).isEmpty();
    }
}
