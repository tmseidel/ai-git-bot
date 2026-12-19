package org.remus.giteabot.prworkflow.maintenance;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ConflictMarkersTest {

    @Test
    void findsConflictMarkersIncludingDiff3ButNotALoneSeparator() {
        assertThat(ConflictMarkers.lines("a\n<<<<<<< HEAD\nb\n||||||| base\nc\n=======\nd\n>>>>>>> main"))
                .containsExactly(2, 4, 8);
        assertThat(ConflictMarkers.lines("Title\n=======\ntext <<<<<<< inline\n<<<<<<<< eight\n")).isEmpty();
        assertThat(ConflictMarkers.lines(">>>>>>>\r\n")).containsExactly(1);
        assertThat(ConflictMarkers.lines(null)).isEmpty();
    }
}
