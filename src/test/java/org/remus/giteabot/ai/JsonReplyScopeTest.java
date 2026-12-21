package org.remus.giteabot.ai;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class JsonReplyScopeTest {

    @Test
    void isActiveOnlyInsideTheScope() {
        assertThat(JsonReplyScope.isActive()).isFalse();

        boolean inside = JsonReplyScope.expectJson(JsonReplyScope::isActive);

        assertThat(inside).isTrue();
        assertThat(JsonReplyScope.isActive()).isFalse();
    }

    @Test
    void nestedScopeKeepsTheOuterOneActive() {
        boolean afterNested = JsonReplyScope.expectJson(() -> {
            JsonReplyScope.expectJson(() -> true);
            return JsonReplyScope.isActive();
        });

        assertThat(afterNested).isTrue();
        assertThat(JsonReplyScope.isActive()).isFalse();
    }

    @Test
    void failingCallClearsTheScope() {
        assertThatThrownBy(() -> JsonReplyScope.expectJson(() -> {
            throw new IllegalStateException("down");
        })).hasMessage("down");

        assertThat(JsonReplyScope.isActive()).isFalse();
    }
}
