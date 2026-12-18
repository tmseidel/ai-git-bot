package org.remus.giteabot.util;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyDescription;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RecordJsonSchemaTest {

    enum Colour {
        RED,
        @JsonProperty("dark-blue") DARK_BLUE
    }

    record Sample(@NotNull @JsonPropertyDescription("the id") Long id,
                  String name,
                  @Min(1) @Max(100) Integer size,
                  Boolean flag,
                  Colour colour,
                  LocalDateTime from,
                  ZoneId zone) {

        Sample {
            size = size == null ? 20 : size;
            colour = colour == null ? Colour.DARK_BLUE : colour;
        }
    }

    record Unsupported(List<String> names) {
    }

    record Primitive(int count) {
    }

    @Test
    void everyComponentBecomesATypedPropertyInComponentOrder() {
        RecordJsonSchema.ObjectSchema schema = RecordJsonSchema.of(Sample.class);

        assertThat(schema.properties().keySet())
                .containsExactly("id", "name", "size", "flag", "colour", "from", "zone");
        assertThat(schema.properties().get("id"))
                .isEqualTo(new RecordJsonSchema.Property("integer", null, null, null, null, "the id"));
        assertThat(schema.properties().get("name").type()).isEqualTo("string");
        assertThat(schema.properties().get("flag").type()).isEqualTo("boolean");
        assertThat(schema.properties().get("from").type()).isEqualTo("string");
        assertThat(schema.properties().get("zone").type()).isEqualTo("string");
        assertThat(schema.required()).containsExactly("id");
    }

    @Test
    void boundsComeFromTheValidationAnnotationsAndDefaultsFromTheConstructor() {
        RecordJsonSchema.ObjectSchema schema = RecordJsonSchema.of(Sample.class);

        assertThat(schema.properties().get("size"))
                .isEqualTo(new RecordJsonSchema.Property("integer", null, 1L, 100L, 20, null));
        assertThat(schema.properties().get("colour"))
                .isEqualTo(new RecordJsonSchema.Property("string", List.of("RED", "dark-blue"), null, null,
                        "dark-blue", null));
    }

    @Test
    void typesWithoutADescriptionAreRefused() {
        assertThatThrownBy(() -> RecordJsonSchema.of(Unsupported.class))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Unsupported.names");
        assertThatThrownBy(() -> RecordJsonSchema.of(Primitive.class))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("primitive");
    }
}
