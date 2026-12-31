package org.remus.giteabot.eventhook.model;

import org.junit.jupiter.api.Test;

import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.*;

class EventHookEventTypeTest {

    @Test
    void wireValues_areDistinct() {
        long distinct = Arrays.stream(EventHookEventType.values())
                .map(EventHookEventType::wireValue)
                .distinct()
                .count();
        assertEquals(EventHookEventType.values().length, distinct);
    }
}
