package org.remus.giteabot.agent.tools.builtin.context;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class CtagsJsonTest {

    @Test
    void missingEmptyOrNonStringFieldsAreNull() {
        assertThat(CtagsJson.field(CtagsJson.parse("{\"name\":\"Foo\"}"), "scope")).isNull();
        assertThat(CtagsJson.field(CtagsJson.parse("{\"scope\":\"\"}"), "scope")).isNull();
        assertThat(CtagsJson.field(CtagsJson.parse("{\"line\": 12}"), "line")).isNull();
    }

    @Test
    void linesThatAreNotJsonObjectsAreSkipped() {
        String output = """
                ctags: Warning: cannot open input file "x"
                {"_type":"tag","name":"Foo"}

                [1,2]
                {"_type": "tag", "name": "Ba""";

        assertThat(CtagsJson.tags(output))
                .singleElement()
                .satisfies(tag -> assertThat(CtagsJson.field(tag, "name")).isEqualTo("Foo"));
        assertThat(CtagsJson.tags(null)).isEmpty();
    }
}
