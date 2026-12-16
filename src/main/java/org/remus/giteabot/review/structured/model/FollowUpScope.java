package org.remus.giteabot.review.structured.model;

import java.util.List;
import java.util.Map;

/**
 * The code a follow-up review may report new findings in: the lines of the pull request head that
 * changed since the head the previous review reviewed, per repository-relative path. A new
 * finding below {@link ReviewSeverity#BLOCKER} must point into one of these ranges; findings that
 * carry over a previous finding are not bound to it.
 *
 * <p>A location matches a range when it is on the {@code HEAD} side of a changed path and its
 * lines lie within {@link #NEAR_LINES} lines of a changed range; a location without lines matches
 * any change of its path.</p>
 *
 * @param fromSha the previously reviewed head the changes are measured from
 * @param changes changed line ranges of the current head, per path
 */
public record FollowUpScope(String fromSha, Map<String, List<LineRange>> changes) {

    /** Lines of context around a change that still count as "in the change". */
    public static final int NEAR_LINES = 3;

    public FollowUpScope {
        changes = changes == null ? Map.of() : Map.copyOf(changes);
    }

    /** An inclusive range of lines of the current head; a pure deletion is the line it was at. */
    public record LineRange(int start, int end) {
    }

    /** Whether a location of the current head lies in, or next to, a change since {@link #fromSha}. */
    public boolean covers(String path, ReviewSide side, Integer startLine, Integer endLine) {
        if (path == null || side != ReviewSide.HEAD) {
            return false;
        }
        List<LineRange> ranges = changes.get(path.strip());
        if (ranges == null || ranges.isEmpty()) {
            return false;
        }
        if (startLine == null) {
            return true;
        }
        int start = startLine;
        int end = endLine == null ? start : endLine;
        return ranges.stream().anyMatch(range -> start <= range.end() + NEAR_LINES
                && end >= range.start() - NEAR_LINES);
    }
}
