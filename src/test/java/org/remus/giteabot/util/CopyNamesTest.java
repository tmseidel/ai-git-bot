package org.remus.giteabot.util;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CopyNamesTest {

    @Test
    void prefixesAFreeName() {
        assertEquals("Copy of Reviewer", CopyNames.unique("Reviewer", name -> false));
    }

    @Test
    void countsUpUntilANameIsFree() {
        Set<String> taken = Set.of("Copy of Reviewer", "Copy of Reviewer (2)");

        assertEquals("Copy of Reviewer (3)", CopyNames.unique("Reviewer", taken::contains));
    }

    @Test
    void asksOncePerCandidate() {
        List<String> asked = new ArrayList<>();

        CopyNames.unique("Reviewer", name -> {
            asked.add(name);
            return asked.size() < 3;
        });

        assertEquals(List.of("Copy of Reviewer", "Copy of Reviewer (2)", "Copy of Reviewer (3)"), asked);
    }

    @Test
    void shortensALongBaseNameToFitTheColumn() {
        String base = "x".repeat(CopyNames.MAX_LENGTH);

        String first = CopyNames.unique(base, name -> false);
        String second = CopyNames.unique(base, first::equals);

        assertEquals(CopyNames.MAX_LENGTH, first.length());
        assertTrue(first.startsWith("Copy of x"));
        assertEquals(CopyNames.MAX_LENGTH, second.length());
        assertTrue(second.endsWith("x (2)"), second);
    }

    @Test
    void doesNotSplitASurrogatePairWhenShortening() {
        // 'Copy of ' leaves 247 chars; an emoji straddling that boundary must be dropped whole.
        String base = "a".repeat(246) + "😀";

        String name = CopyNames.unique(base, n -> false);

        assertEquals("Copy of " + "a".repeat(246), name);
    }

    @Test
    void treatsAMissingBaseNameAsEmpty() {
        assertEquals("Copy of ", CopyNames.unique(null, name -> false));
    }
}
