package org.remus.giteabot.prworkflow.maintenance;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Finds Git conflict markers in file content: lines starting with seven {@code <}, {@code >} or
 * {@code |} characters followed by a space or the line end ({@code diff3} style included). A lone
 * {@code =======} line is not reported, since it is common outside conflicts (e.g. Markdown or
 * reStructuredText headings) and never appears without the opening and closing markers.
 */
final class ConflictMarkers {

    private static final Pattern MARKER = Pattern.compile("^(?:<{7}|>{7}|\\|{7})(?: .*)?$");

    private ConflictMarkers() {
    }

    /** The 1-based line numbers of the conflict markers in {@code content}, in order. */
    static List<Integer> lines(String content) {
        List<Integer> found = new ArrayList<>();
        if (content == null || content.isEmpty()) {
            return found;
        }
        String[] lines = content.split("\\r?\\n", -1);
        for (int i = 0; i < lines.length; i++) {
            if (MARKER.matcher(lines[i]).matches()) {
                found.add(i + 1);
            }
        }
        return found;
    }
}
