package org.remus.giteabot.review.structured;

import lombok.RequiredArgsConstructor;
import org.remus.giteabot.config.BotLanguages;
import org.remus.giteabot.config.ReviewCommentProperties;
import org.remus.giteabot.review.structured.model.CodeSuggestion;
import org.remus.giteabot.review.structured.model.FinalizedReview;
import org.remus.giteabot.review.structured.model.ReviewConclusion;
import org.remus.giteabot.review.structured.model.ReviewSeverity;
import org.remus.giteabot.util.DataFences;
import org.remus.giteabot.util.TextSupport;
import org.springframework.stereotype.Component;

import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Renders a finalized review into the single application-owned comment layout: verdict, assessment,
 * severity totals, findings, coverage. The model supplies field content only — headings, ordering,
 * counts, references, icons and the feedback footer position belong to this class, so every agentic
 * review looks the same regardless of provider or learning settings.
 *
 * <p>Display order is severity, then location, then the finding's ordinal (the input is
 * ordinal-ordered and the sort is stable). The ordinal is never derived from display order, which is
 * why re-sorting cannot renumber a finding.</p>
 *
 * <p>The fixed texts (headings, labels, notices) are in the bot's response language (#680), English
 * when it is not set. Severity tokens and references stay untranslated: commands and the
 * finding-header guard depend on them.</p>
 *
 * <p>Field content is untrusted: a line that would open a heading, quote, table, thematic break or a
 * second finding header is escaped, so model text can never forge review structure. Fenced code
 * blocks are kept, and closed at the end of their field, so code suggestions stay readable.</p>
 */
@Component
@RequiredArgsConstructor
public class ReviewCommentRenderer {

    private final ReviewCommentProperties properties;

    private static final String FINDING_SEVERITY = "(BLOCKER|MEDIUM|LOW)";

    /** Finding header shape; model text matching it is neutralized so it cannot spoof one. */
    private static final Pattern FINDING_HEADER_LIKE =
            Pattern.compile("^" + FINDING_SEVERITY + "\\s*\\u00B7");

    private static final Pattern FENCE = Pattern.compile("^(`{3,}|~{3,})");

    private static final Pattern THEMATIC_BREAK = Pattern.compile("^(-{2,}|={2,}|\\*{3,}|_{3,})$");

    static final String INCONCLUSIVE_NOTICE = new Texts(null).get("inconclusiveNotice");

    public String render(FinalizedReview review) {
        return render(review, ReviewLinkStyle.NONE);
    }

    public String render(FinalizedReview review, ReviewLinkStyle linkStyle) {
        return render(review, linkStyle, null);
    }

    /**
     * @param language the bot's response language code, {@code null} for English
     */
    public String render(FinalizedReview review, ReviewLinkStyle linkStyle, String language) {
        return render(review, linkStyle, language, Map.of());
    }

    /**
     * @param inline the findings that are only listed, because a comment on their lines already has
     *               their text: from the finding's reference to the one that comment names, which is an
     *               earlier one for a finding a re-review carries over
     */
    public String render(FinalizedReview review, ReviewLinkStyle linkStyle, String language,
                         Map<String, String> inline) {
        ReviewLinkStyle links = linkStyle == null ? ReviewLinkStyle.NONE : linkStyle;
        Texts texts = new Texts(language);
        StringBuilder out = new StringBuilder();

        out.append("# \uD83E\uDD16 ").append(texts.get("title")).append(" · ")
                .append(inline(review.reference())).append("\n\n");
        out.append(verdictLine(review, texts)).append("\n\n");
        if (review.followUp() != null) {
            out.append(followUpLine(review, texts)).append("\n\n");
        }

        out.append("## \uD83D\uDCDD ").append(texts.get("assessment")).append(" · ")
                .append(inline(review.assessmentReference())).append("\n\n");
        out.append(block(review.summary(), texts.notSpecified())).append('\n');

        if (review.conclusion() == ReviewConclusion.INCONCLUSIVE) {
            out.append("\n> ").append(texts.get("inconclusiveNotice")).append('\n');
        }

        appendFindings(out, review, links, texts, inline);
        appendResolved(out, review, texts);
        appendCoverage(out, review, texts);
        appendFooter(out, texts);
        return out.toString().stripTrailing();
    }

    /** The comment's fixed texts in one language; keys are below {@code review.comment.}. */
    private record Texts(String language) {

        String get(String key) {
            return BotLanguages.text(language, "review.comment." + key);
        }

        String get(String key, Object... args) {
            return BotLanguages.text(language, "review.comment." + key, args);
        }

        String notSpecified() {
            return get("notSpecified");
        }
    }

    /** One line a reader can decide on: how alarming the review is, and how many of each severity. */
    private static String verdictLine(FinalizedReview review, Texts texts) {
        String verdict = switch (review.conclusion()) {
            case FINDINGS_PRESENT -> "⚠️ **" + texts.get("verdict.findingsPresent") + "**";
            case NO_FINDINGS -> "✅ **" + texts.get("verdict.noFindings") + "**";
            case INCONCLUSIVE -> "❓ **" + texts.get("verdict.inconclusive") + "**";
        };
        FinalizedReview.SeverityCounts counts = review.counts();
        return verdict + " — " + count("BLOCKER", counts.blocker()) + " · "
                + count("MEDIUM", counts.medium()) + " · " + count("LOW", counts.low());
    }

    /**
     * A follow-up review's progress against the previous review: how many of its findings were
     * resolved, how many are still open, and how many findings are new.
     */
    private static String followUpLine(FinalizedReview review, Texts texts) {
        FinalizedReview.FollowUp followUp = review.followUp();
        long stillOpen = review.findings().stream().filter(finding -> finding.continues() != null).count();
        long added = review.findings().size() - stillOpen;
        return "\uD83D\uDD01 " + texts.get("followUp.progress", inline(followUp.previousReference()),
                String.valueOf(followUp.resolved().size()), String.valueOf(stillOpen), String.valueOf(added));
    }

    /** The previous review's findings this follow-up found fixed, with the reason. */
    private static void appendResolved(StringBuilder out, FinalizedReview review, Texts texts) {
        if (review.followUp() == null || review.followUp().resolved().isEmpty()) {
            return;
        }
        out.append("## ✅ ").append(texts.get("followUp.resolved",
                        inline(review.followUp().previousReference())))
                .append(" · ").append(review.followUp().resolved().size()).append("\n\n");
        for (FinalizedReview.Resolved resolved : review.followUp().resolved()) {
            out.append("- ~~`").append(inline(resolved.reference())).append("` · ")
                    .append(inline(resolved.title())).append("~~ — ").append(inline(resolved.reason()))
                    .append('\n');
        }
        out.append('\n');
    }

    private static String count(String severity, int value) {
        return severityIcon(ReviewSeverity.valueOf(severity)) + " **" + value + "** "
                + severity.toLowerCase(Locale.ROOT);
    }

    private static void appendFindings(StringBuilder out, FinalizedReview review,
                                       ReviewLinkStyle links, Texts texts, Map<String, String> inline) {
        out.append("\n---\n\n");
        if (review.findings().isEmpty()) {
            out.append("## ✅ ").append(texts.get("findings")).append("\n\n");
            out.append(texts.get("noFindingsReported")).append('\n');
            return;
        }
        out.append("## \uD83D\uDD0E ").append(texts.get("findings")).append(" · ")
                .append(review.findings().size()).append("\n\n");
        List<FinalizedReview.Finding> findings = ordered(review.findings());
        appendInlineList(out, findings, links, texts, inline);
        for (FinalizedReview.Finding finding : findings) {
            if (!inline.containsKey(finding.reference())) {
                appendFinding(out, finding, links, texts);
            }
        }
    }

    /** One line for each finding whose text is in a comment on its lines or file. */
    private static void appendInlineList(StringBuilder out, List<FinalizedReview.Finding> findings,
                                         ReviewLinkStyle links, Texts texts, Map<String, String> inline) {
        if (inline.isEmpty()) {
            return;
        }
        out.append(texts.get("inlineFindings")).append("\n\n");
        for (FinalizedReview.Finding finding : findings) {
            String commented = inline.get(finding.reference());
            if (commented == null) {
                continue;
            }
            out.append("- ").append(headline(finding));
            if (!finding.locations().isEmpty()) {
                out.append(" · ").append(locationLabel(finding.locations().getFirst(), links));
            }
            if (!commented.equals(finding.reference())) {
                out.append(" · _").append(stillOpen(commented, texts)).append('_');
            }
            out.append('\n');
        }
        out.append('\n');
    }

    private static void appendFinding(StringBuilder out, FinalizedReview.Finding finding,
                                      ReviewLinkStyle links, Texts texts) {
        out.append("### ").append(severityIcon(finding.severity())).append(' ')
                .append(finding.severity()).append(" · `").append(inline(finding.reference()))
                .append("` · ").append(inline(finding.title())).append("\n\n");
        appendFindingText(out, finding, links, texts);
        appendSuggestion(out, finding.suggestion(), texts);
    }

    private static void appendFindingText(StringBuilder out, FinalizedReview.Finding finding,
                                          ReviewLinkStyle links, Texts texts) {
        if (finding.continues() != null) {
            out.append("_").append(stillOpen(finding.continues(), texts)).append("_\n\n");
        }

        appendField(out, texts.get("explanation"), finding.explanation(), texts);

        String where = "**" + texts.get("where") + "**\n\n";
        if (finding.locations().isEmpty()) {
            out.append(where).append('_').append(texts.get("noLocation")).append("_\n\n");
        } else {
            out.append(where);
            for (FinalizedReview.Location location : finding.locations()) {
                out.append("- \uD83D\uDCCD ").append(locationLabel(location, links)).append(" · ")
                        .append(location.side()).append("\n");
                out.append("  > ").append(inline(location.description())).append('\n');
            }
            out.append('\n');
        }

        appendField(out, texts.get("impact"), finding.impact(), texts);
        appendField(out, texts.get("recommendation"), finding.recommendation(), texts);
    }

    private static String stillOpen(String reference, Texts texts) {
        return texts.get("followUp.stillOpen", "`" + inline(reference) + "`");
    }

    /** The suggested change as a diff, so it is readable where it cannot be applied with one click. */
    private static void appendSuggestion(StringBuilder out, CodeSuggestion suggestion, Texts texts) {
        if (suggestion == null) {
            return;
        }
        out.append("**").append(texts.get("suggestion")).append("** · `").append(inline(suggestion.path()))
                .append(lineSuffix(suggestion.startLine(), suggestion.endLine())).append("`\n\n");
        DataFences.append(out, "diff", stripControl(suggestion.toDiff()));
        out.append('\n');
    }

    /** The text above a finding's inline suggestion: which finding the change fixes. */
    public String renderSuggestionComment(FinalizedReview.Finding finding) {
        return headline(finding);
    }

    /**
     * The whole finding as a comment on its lines or file.
     *
     * @param withDiff whether to show the suggested change as a diff, for a provider that cannot apply
     *                 it from the comment
     */
    public String renderInlineFinding(FinalizedReview.Finding finding, ReviewLinkStyle linkStyle,
                                      String language, boolean withDiff) {
        Texts texts = new Texts(language);
        StringBuilder out = new StringBuilder(headline(finding)).append("\n\n");
        appendFindingText(out, finding, linkStyle == null ? ReviewLinkStyle.NONE : linkStyle, texts);
        if (withDiff) {
            appendSuggestion(out, finding.suggestion(), texts);
        }
        return out.toString().stripTrailing();
    }

    /** Whether the comment is the one posted on the lines of the finding with the given reference. */
    public static boolean isInlineCommentOf(String comment, String reference) {
        String firstLine = comment.lines().findFirst().orElse("");
        return Arrays.stream(ReviewSeverity.values())
                .anyMatch(severity -> firstLine.startsWith(headlineStart(severity, reference)));
    }

    private static String headline(FinalizedReview.Finding finding) {
        return headlineStart(finding.severity(), finding.reference()) + inline(finding.title()) + "**";
    }

    private static String headlineStart(ReviewSeverity severity, String reference) {
        return severityIcon(severity) + " **" + severity + " · `" + inline(reference) + "` · ";
    }

    private static void appendField(StringBuilder out, String label, String value, Texts texts) {
        out.append("**").append(label).append("**\n\n").append(block(value, texts.notSpecified()))
                .append("\n\n");
    }

    /**
     * The coverage section, without the fields the model left empty: {@code reviewedAreas} and
     * {@code limitations} are optional (only an inconclusive review must state its limitations), so
     * an empty field is not rendered and the section is left out when nothing is left to show.
     */
    private static void appendCoverage(StringBuilder out, FinalizedReview review, Texts texts) {
        boolean hasCoverage = !TextSupport.isBlank(review.reviewedAreas())
                || !TextSupport.isBlank(review.limitations())
                || !TextSupport.isBlank(review.coverageNote());
        if (hasCoverage) {
            out.append("---\n\n## \uD83E\uDDED ").append(texts.get("coverage")).append("\n\n");
            appendOptionalField(out, texts.get("reviewed"), review.reviewedAreas(), texts);
            appendOptionalField(out, texts.get("notVerified"), review.limitations(), texts);
            appendOptionalField(out, texts.get("coverageNote"), review.coverageNote(), texts);
        }
        String rendered = out.toString().stripTrailing();
        out.setLength(0);
        out.append(rendered).append('\n');
    }

    private static void appendOptionalField(StringBuilder out, String label, String value,
                                            Texts texts) {
        if (!TextSupport.isBlank(value)) {
            appendField(out, label, value, texts);
        }
    }

    /**
     * Instance branding, configured per deployment and rendered as Markdown. An empty or blank value
     * publishes the review without a footer instead of leaving a stray rule behind.
     */
    private void appendFooter(StringBuilder out, Texts texts) {
        String footer = properties == null ? null : properties.getFooter();
        if (footer == null || footer.isBlank()) {
            return;
        }
        out.append("\n---\n\n").append(block(footer, texts.notSpecified())).append('\n');
    }

    private static String severityIcon(ReviewSeverity severity) {
        return switch (severity) {
            case BLOCKER -> "\uD83D\uDD34";
            case MEDIUM -> "\uD83D\uDFE0";
            case LOW -> "\uD83D\uDFE1";
        };
    }

    /** Path, lines and side in code style, linked when the provider can address the line range. */
    private static String locationLabel(FinalizedReview.Location location, ReviewLinkStyle links) {
        String text = location.path() + lineSuffix(location);
        String url = links.fileUrl(new ReviewLinkStyle.FileRef(location.path(), location.side(),
                location.startLine(), location.endLine()));
        return url == null ? "`" + text + "`" : "[`" + text + "`](" + url + ")";
    }

    private static String lineSuffix(FinalizedReview.Location location) {
        return lineSuffix(location.startLine(), location.endLine());
    }

    private static String lineSuffix(Integer startLine, Integer endLine) {
        if (startLine == null) {
            return "";
        }
        if (endLine == null || endLine.equals(startLine)) {
            return ":" + startLine;
        }
        return ":" + startLine + "–" + endLine;
    }

    private static List<FinalizedReview.Finding> ordered(List<FinalizedReview.Finding> findings) {
        return findings.stream()
                .sorted(Comparator
                        .comparingInt((FinalizedReview.Finding finding) -> rank(finding.severity()))
                        .thenComparingInt(finding -> finding.locations().isEmpty() ? 1 : 0)
                        .thenComparing(ReviewCommentRenderer::firstPath, String::compareTo)
                        .thenComparingInt(ReviewCommentRenderer::firstStartLine))
                .toList();
    }

    private static int rank(ReviewSeverity severity) {
        return switch (severity) {
            case BLOCKER -> 0;
            case MEDIUM -> 1;
            case LOW -> 2;
        };
    }

    private static String firstPath(FinalizedReview.Finding finding) {
        return finding.locations().isEmpty() ? "" : finding.locations().getFirst().path();
    }

    private static int firstStartLine(FinalizedReview.Finding finding) {
        if (finding.locations().isEmpty()) {
            return Integer.MAX_VALUE;
        }
        Integer start = finding.locations().getFirst().startLine();
        return start == null ? Integer.MAX_VALUE : start;
    }

    /** Single-line text: a value that would break the line layout is collapsed. */
    static String inline(String value) {
        if (value == null || value.isBlank()) {
            return "";
        }
        return stripControl(value).replaceAll("\\s+", " ").strip();
    }

    /**
     * Multi-line field content. Blank-line runs are collapsed, and lines that would open review
     * structure are escaped: a title or explanation must never be able to create a heading, quote,
     * table, rule or a second, fake finding block.
     * <p>
     * Fenced code blocks are kept, since a code suggestion is only readable as one. Their content
     * renders as code and so cannot forge structure; a fence still open at the end of the field is
     * closed here, so it cannot swallow the rest of the comment.
     */
    static String block(String value) {
        return block(value, new Texts(null).notSpecified());
    }

    /** As {@link #block(String)}, with {@code notSpecified} standing in for empty content. */
    static String block(String value, String notSpecified) {
        if (value == null || value.isBlank()) {
            return notSpecified;
        }
        StringBuilder out = new StringBuilder();
        boolean previousBlank = true;
        String openFence = null;
        for (String raw : stripControl(value).replace("\r\n", "\n").replace('\r', '\n')
                .split("\n", -1)) {
            String line = raw.stripTrailing();
            if (openFence != null) {
                out.append(line).append('\n');
                if (closesFence(line, openFence)) {
                    openFence = null;
                    previousBlank = false;
                }
                continue;
            }
            String opener = fenceOpener(line);
            if (opener != null) {
                openFence = opener;
                previousBlank = false;
                out.append(line).append('\n');
                continue;
            }
            if (line.isBlank()) {
                if (previousBlank) {
                    continue;
                }
                previousBlank = true;
                out.append('\n');
                continue;
            }
            previousBlank = false;
            out.append(guard(line)).append('\n');
        }
        if (openFence != null) {
            out.append(openFence).append('\n');
        }
        String rendered = out.toString().stripTrailing();
        return rendered.isEmpty() ? notSpecified : rendered;
    }

    /**
     * The fence marker ({@code ```} or {@code ~~~}, at least three) when {@code line} opens a
     * CommonMark fenced code block, otherwise {@code null}. A backtick fence whose info string
     * contains a backtick is no fence, and neither is a line indented by four or more spaces.
     */
    private static String fenceOpener(String line) {
        if (leadingSpaces(line) > 3) {
            return null;
        }
        Matcher matcher = FENCE.matcher(line.stripLeading());
        if (!matcher.lookingAt()) {
            return null;
        }
        String marker = matcher.group(1);
        String info = line.stripLeading().substring(marker.length());
        if (marker.charAt(0) == '`' && info.indexOf('`') >= 0) {
            return null;
        }
        return marker;
    }

    /** Whether {@code line} closes a fence opened with {@code marker}: same character, at least as long, nothing after it. */
    private static boolean closesFence(String line, String marker) {
        if (leadingSpaces(line) > 3) {
            return false;
        }
        String stripped = line.strip();
        if (stripped.length() < marker.length()) {
            return false;
        }
        char fenceChar = marker.charAt(0);
        for (int i = 0; i < stripped.length(); i++) {
            if (stripped.charAt(i) != fenceChar) {
                return false;
            }
        }
        return true;
    }

    private static int leadingSpaces(String line) {
        int count = 0;
        while (count < line.length() && line.charAt(count) == ' ') {
            count++;
        }
        return count;
    }

    private static String guard(String line) {
        String stripped = line.stripLeading();
        if (stripped.startsWith("#") || stripped.startsWith(">") || stripped.startsWith("|")
                || FENCE.matcher(stripped).lookingAt()
                || THEMATIC_BREAK.matcher(stripped).matches()
                || looksLikeFindingHeader(stripped)) {
            return "\\" + line;
        }
        return line;
    }

    /** Matches a finding header in model text, with or without a leading severity icon. */
    private static boolean looksLikeFindingHeader(String line) {
        String withoutPrefix = line.replaceAll("^[^\\p{L}]+", "");
        return FINDING_HEADER_LIKE.matcher(withoutPrefix).lookingAt();
    }

    private static String stripControl(String value) {
        StringBuilder out = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '\t') {
                out.append("    ");
            } else if (c >= 0x20 || c == '\n' || c == '\r') {
                out.append(c);
            }
        }
        return out.toString();
    }
}
