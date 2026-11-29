package org.remus.giteabot.agent.tools.builtin.context;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class CtagsJsonTest {

    @Test
    void readsAStringFieldWithOrWithoutSpaceAfterTheColon() {
        assertThat(CtagsJson.field("{\"name\": \"Foo\", \"kind\":\"class\"}", "name")).isEqualTo("Foo");
        assertThat(CtagsJson.field("{\"name\": \"Foo\", \"kind\":\"class\"}", "kind")).isEqualTo("class");
    }

    @Test
    void unescapesEscapedCharacters() {
        assertThat(CtagsJson.field("{\"signature\":\"(String \\\"a\\\")\"}", "signature"))
                .isEqualTo("(String \"a\")");
    }

    @Test
    void missingEmptyOrNonStringFieldsAreNull() {
        assertThat(CtagsJson.field("{\"name\":\"Foo\"}", "scope")).isNull();
        assertThat(CtagsJson.field("{\"scope\":\"\"}", "scope")).isNull();
        assertThat(CtagsJson.field("{\"line\": 12}", "line")).isNull();
    }
}
