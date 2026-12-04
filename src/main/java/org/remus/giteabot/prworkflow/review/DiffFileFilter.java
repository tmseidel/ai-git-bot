package org.remus.giteabot.prworkflow.review;

import lombok.extern.slf4j.Slf4j;

import org.remus.giteabot.util.GlobSet;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Strips per-file sections from a unified diff whose file path matches an
 * operator-configured exclude pattern ({@link org.remus.giteabot.util.Globs} syntax: {@code *.lock} at any
 * depth, {@code generated/**} from the root, {@code !} to keep a file again).
 *
 * <p>Stateless and side-effect free. Splits the diff on {@code diff --git}
 * headers, drops any section whose new path (the {@code b/} side, or the
 * {@code a/} side for deletions) matches an exclude pattern, and re-joins the
 * survivors. An empty pattern list is a no-op — the diff is returned unchanged.</p>
 */
@Slf4j
public final class DiffFileFilter {

    private static final Pattern DIFF_HEADER = Pattern.compile(
            "^diff --git a/(.+?) b/(.+?)$", Pattern.MULTILINE);

    /**
     * Removes every diff section whose file path matches a pattern.
     *
     * @param rawDiff  the full unified diff (may be {@code null}/blank)
     * @param excludes the exclude patterns; when empty the diff is returned as-is
     * @return the filtered diff, or the original when nothing matched or input
     *         was not a recognizable diff
     */
    public static String filter(String rawDiff, GlobSet excludes) {
        if (rawDiff == null || rawDiff.isBlank() || excludes.isEmpty()) {
            return rawDiff;
        }

        Matcher m = DIFF_HEADER.matcher(rawDiff);
        List<Integer> starts = new ArrayList<>();
        List<String> paths = new ArrayList<>();
        while (m.find()) {
            starts.add(m.start());
            String bPath = m.group(2);
            String aPath = m.group(1);
            paths.add("/dev/null".equals(bPath) ? aPath : bPath);
        }
        if (starts.isEmpty()) {
            return rawDiff;
        }

        StringBuilder out = new StringBuilder(rawDiff.length());
        int excluded = 0;
        for (int i = 0; i < starts.size(); i++) {
            int segStart = starts.get(i);
            int segEnd = (i + 1 < starts.size()) ? starts.get(i + 1) : rawDiff.length();
            String path = paths.get(i);
            if (excludes.matches(path)) {
                excluded++;
                log.debug("Excluding file from review diff: {}", path);
            } else {
                out.append(rawDiff, segStart, segEnd);
            }
        }

        if (excluded > 0) {
            log.info("Filtered {} file section(s) from review diff", excluded);
        }
        return out.toString();
    }

    private DiffFileFilter() {
    }
}
