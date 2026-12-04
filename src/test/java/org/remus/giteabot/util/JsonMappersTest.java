package org.remus.giteabot.util;

import org.junit.jupiter.api.Test;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class JsonMappersTest {

    @Test
    void lenientMapperIgnoresContentAfterTheFirstValueLikeJackson2() {
        assertThat(JsonMappers.lenient().readValue("{\"a\":1} trailing", Map.class)).containsEntry("a", 1);
        assertThat(JsonMappers.lenient().readTree("{\"a\":1} x").get("a").asInt()).isEqualTo(1);
    }

    @Test
    void theDefaultMapperRejectsTrailingContent() {
        assertThatThrownBy(() -> new ObjectMapper().readValue("{\"a\":1} trailing", Map.class))
                .isInstanceOf(JacksonException.class);
    }
}
