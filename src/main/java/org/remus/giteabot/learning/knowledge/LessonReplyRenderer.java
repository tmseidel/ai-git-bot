package org.remus.giteabot.learning.knowledge;

import org.remus.giteabot.config.model.LocalizedText;
import org.remus.giteabot.learning.feedback.FeedbackLinks;
import org.remus.giteabot.learning.knowledge.model.LessonReference;
import org.remus.giteabot.learning.knowledge.model.LessonState;

import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Renders the bot's answers to lesson commands — a deterministic function of persisted records, so
 * the same question always gets the same answer and no model is involved.
 *
 * <p>Every answer that could lead to an activation shows the exact text, the revision, the scope —
 * spelling out a repository-wide effect — the evidence and its validation state, so a maintainer
 * approves what they read and nothing else. Overviews name their bot: several bots may share one
 * Git account and each lists only its own lessons.</p>
 *
 * <p>Fixed texts are posted in the bot's response language ({@code language}, English when not
 * set, #687). Lesson texts, references, states, verdicts and commands stay as they are: states and
 * commands are the vocabulary the commands accept, and validation issues are the service's own
 * diagnostics.</p>
 */
public final class LessonReplyRenderer {

    private static final DateTimeFormatter DAY =
            DateTimeFormatter.ofPattern("yyyy-MM-dd").withZone(ZoneOffset.UTC);
    private static final DateTimeFormatter TIMESTAMP =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm 'UTC'").withZone(ZoneOffset.UTC);

    private static final List<LessonState> GROUP_ORDER = List.of(LessonState.ACTIVE,
            LessonState.CANDIDATE, LessonState.STALE, LessonState.DISABLED, LessonState.REJECTED,
            LessonState.SUPERSEDED);

    private LessonReplyRenderer() {
    }

    /** Vocabulary reminder appended to explanations and refusals. */
    public static String footer(String mention, String language) {
        return text(language, "lesson.reply.footer", mention == null ? "@bot" : mention);
    }

    public static String help(LocalizedText message, String mention, String language) {
        return message.in(language) + "\n\n" + footer(mention, language);
    }

    public static String rejected(LessonRejectedException rejection, String mention,
                                  String language) {
        return rejection.getText().in(language) + "\n\n" + footer(mention, language);
    }

    /** Answer to {@code propose} and {@code revise}: the candidate exactly as it would be activated. */
    public static String candidate(KnowledgeLessonService.Detail detail, int revision, String botName,
                                   String mention, FeedbackLinks links, String language) {
        KnowledgeLessonService.Summary summary = detail.summary();
        KnowledgeLessonService.RevisionView candidate = revisionOf(detail, revision);
        String named = LessonReference.revision(summary.reference(), revision);
        StringBuilder sb = new StringBuilder();
        sb.append(text(language, "lesson.reply.candidate", named, botName)).append("\n\n");
        quote(sb, candidate.text());
        sb.append('\n');
        scope(sb, summary, candidate, language);
        if (candidate.repositoryWide() && !detail.suggestedPaths().isEmpty()) {
            sb.append(text(language, "lesson.reply.suggestedScopeFromFinding",
                    String.join(", ", detail.suggestedPaths()))).append('\n');
        }
        evidence(sb, candidate, links, language);
        source(sb, candidate, language);
        validation(sb, summary.validation(), language);
        if (summary.activeRevision() != null && summary.activeRevision() != revision) {
            sb.append(text(language, "lesson.reply.untilThen",
                    LessonReference.revision(summary.reference(), summary.activeRevision())))
                    .append('\n');
        }
        sb.append('\n').append(text(language, "lesson.reply.candidate.next",
                "`" + mention + " learning activate " + named + "`",
                "`" + mention + " learning reject " + named + "`"));
        return sb.toString();
    }

    public static String activated(KnowledgeLessonService.Detail detail, String mention,
                                   String language) {
        KnowledgeLessonService.Summary summary = detail.summary();
        KnowledgeLessonService.RevisionView active = summary.current();
        StringBuilder sb = new StringBuilder();
        sb.append(text(language, "lesson.reply.activated", summary.currentReference(),
                active.activatedBy())).append("\n\n");
        quote(sb, active.text());
        sb.append('\n');
        scope(sb, summary, active, language);
        sb.append('\n').append(text(language, "lesson.reply.activated.next",
                "`" + mention + " learning disable " + summary.reference() + "`"));
        return sb.toString();
    }

    public static String disabled(KnowledgeLessonService.Detail detail, int revision,
                                  String mention, String language) {
        String reference = detail.summary().reference();
        return text(language, "lesson.reply.disabled", reference,
                LessonReference.revision(reference, revision),
                "`" + mention + " learning show " + reference + "`");
    }

    public static String rejectedCandidate(KnowledgeLessonService.Detail detail, int revision,
                                           String mention, String language) {
        String reference = detail.summary().reference();
        return text(language, "lesson.reply.rejectedCandidate",
                LessonReference.revision(reference, revision),
                "`" + mention + " learning revise " + reference + " <lesson>`");
    }

    public static String list(LessonState filter, KnowledgeLessonService.ListPage page,
                              String botName, String repository, String mention,
                              FeedbackLinks links, String language) {
        String header = text(language, "lesson.reply.list.header", botName, repository)
                + (filter == null ? "" : " · " + text(language, "lesson.reply.list.only",
                filter.label()));
        if (page.rows().isEmpty()) {
            return text(language, "lesson.reply.list.empty", header) + "\n\n"
                    + footer(mention, language);
        }
        Map<LessonState, List<KnowledgeLessonService.Summary>> groups = new EnumMap<>(LessonState.class);
        for (KnowledgeLessonService.Summary row : page.rows()) {
            groups.computeIfAbsent(row.state(), state -> new ArrayList<>()).add(row);
        }
        StringBuilder sb = new StringBuilder(header).append('\n');
        for (LessonState state : GROUP_ORDER) {
            List<KnowledgeLessonService.Summary> rows = groups.get(state);
            if (rows == null) {
                continue;
            }
            sb.append("\n**").append(capitalize(state.label())).append("**\n");
            for (KnowledgeLessonService.Summary row : rows) {
                KnowledgeLessonService.RevisionView current = row.current();
                sb.append("- **").append(row.currentReference()).append("** · ")
                        .append(paths(current, language))
                        .append(" · ").append(text(language, row.usageCount() == 1
                                ? "lesson.reply.list.usedInOne" : "lesson.reply.list.usedInMany",
                                row.usageCount()));
                if (row.pendingRevision() != null) {
                    sb.append(" · ").append(text(language, "lesson.reply.list.waiting",
                            LessonReference.revision(row.reference(), row.pendingRevision())));
                }
                sb.append('\n');
                sb.append("  ").append(firstLine(current.text())).append('\n');
                List<String> cited = new ArrayList<>();
                for (KnowledgeLessonService.EvidenceView evidence : current.evidence()) {
                    cited.add(evidenceLabel(evidence, links, language));
                }
                if (!cited.isEmpty()) {
                    sb.append("  ").append(text(language, "lesson.reply.evidence",
                            String.join(", ", cited))).append('\n');
                }
                if (!row.validation().valid()) {
                    sb.append("  ⚠ ").append(String.join("; ", issues(row.validation(), language)))
                            .append('\n');
                }
            }
        }
        if (page.nextCursor() != null) {
            String command = "`" + mention + " learning list"
                    + (filter == null ? "" : " " + filter.label())
                    + " page: " + page.nextCursor() + "`";
            sb.append('\n').append(text(language, "lesson.reply.nextPage", command)).append('\n');
        }
        sb.append('\n').append(text(language, "lesson.reply.list.inspect",
                "`" + mention + " learning show L…`"));
        return sb.toString().trim();
    }

    public static String show(KnowledgeLessonService.Detail detail, String botName, String mention,
                              FeedbackLinks links, String language) {
        KnowledgeLessonService.Summary summary = detail.summary();
        StringBuilder sb = new StringBuilder();
        sb.append(text(language, "lesson.reply.show.header", summary.reference(),
                summary.state().label(), botName,
                summary.repoOwner() + "/" + summary.repoName())).append('\n');
        if (summary.activeRevision() != null) {
            sb.append(text(language, "lesson.reply.show.activeRevision",
                    LessonReference.revision(summary.reference(), summary.activeRevision())))
                    .append('\n');
        }
        if (summary.pendingRevision() != null) {
            sb.append(text(language, "lesson.reply.show.waitingCandidate",
                    LessonReference.revision(summary.reference(), summary.pendingRevision())))
                    .append('\n');
        }
        sb.append(text(language, summary.usageCount() == 1
                ? "lesson.reply.show.usedInOne" : "lesson.reply.show.usedInMany",
                summary.usageCount())).append('\n');
        validation(sb, summary.validation(), language);
        if (summary.current().repositoryWide() && !detail.suggestedPaths().isEmpty()) {
            sb.append(text(language, "lesson.reply.suggestedScope",
                    String.join(", ", detail.suggestedPaths()))).append('\n');
        }
        sb.append("\n**").append(text(language, "lesson.reply.show.revisions")).append("**\n");
        for (KnowledgeLessonService.RevisionView revision : detail.revisions().reversed()) {
            sb.append("\n- **").append(LessonReference.revision(summary.reference(),
                    revision.number())).append("** · ").append(revision.state().label())
                    .append(" · ").append(paths(revision, language))
                    .append(" · ").append(text(language, "lesson.reply.show.writtenBy",
                            revision.createdBy(), TIMESTAMP.format(revision.createdAt())));
            if (revision.activationProvenance() != null) {
                sb.append(" · ").append(text(language, "lesson.reply.show.activatedBy",
                        revision.activatedBy(), revision.activationProvenance().name()
                                .toLowerCase(Locale.ROOT).replace('_', '-')));
            }
            sb.append('\n');
            sb.append("  > ").append(revision.text().replace("\n", "\n  > ")).append('\n');
            List<String> cited = new ArrayList<>();
            for (KnowledgeLessonService.EvidenceView evidence : revision.evidence()) {
                cited.add(evidenceLabel(evidence, links, language));
            }
            if (!cited.isEmpty()) {
                sb.append("  ").append(text(language, "lesson.reply.evidence",
                        String.join(", ", cited))).append('\n');
            }
        }
        if (!detail.history().isEmpty()) {
            sb.append("\n**").append(text(language, "lesson.reply.show.history")).append("**\n");
            for (KnowledgeLessonService.HistoryEntry entry : detail.history()) {
                String event = entry.type().label() + (entry.revision() == null ? ""
                        : " " + LessonReference.revision(summary.reference(), entry.revision()));
                sb.append("- ").append(TIMESTAMP.format(entry.at())).append(" · ")
                        .append(text(language, "lesson.reply.by", event, entry.actor()));
                if (entry.detail() != null && !entry.detail().isBlank()) {
                    sb.append(" — ").append(firstLine(entry.detail()));
                }
                sb.append('\n');
            }
        }
        sb.append('\n').append(text(language, "lesson.reply.show.listAll",
                "`" + mention + " learning list`"));
        return sb.toString();
    }

    // ------------------------------------------------------------------ parts

    private static void scope(StringBuilder sb, KnowledgeLessonService.Summary summary,
                              KnowledgeLessonService.RevisionView revision, String language) {
        String repository = summary.repoOwner() + "/" + summary.repoName();
        if (revision.repositoryWide()) {
            sb.append(text(language, "lesson.reply.scope.repositoryWide", repository));
        } else {
            sb.append(text(language, "lesson.reply.scope.paths", repository,
                    "`" + String.join("`, `", revision.paths()) + "`"));
        }
        sb.append('\n');
    }

    private static String paths(KnowledgeLessonService.RevisionView revision, String language) {
        return revision.repositoryWide() ? text(language, "lesson.reply.repositoryWide")
                : "`" + String.join("`, `", revision.paths()) + "`";
    }

    private static void evidence(StringBuilder sb, KnowledgeLessonService.RevisionView revision,
                                 FeedbackLinks links, String language) {
        List<String> cited = new ArrayList<>();
        for (KnowledgeLessonService.EvidenceView evidence : revision.evidence()) {
            String verdict = evidence.verdict() == null ? "" : " " + evidence.verdict().token();
            String label = evidenceLabel(evidence, links, language) + " — `"
                    + evidence.targetReference() + "`" + verdict;
            cited.add(evidence.actor() == null ? label
                    : text(language, "lesson.reply.by", label, evidence.actor()));
        }
        sb.append(text(language, "lesson.reply.evidence", cited.isEmpty()
                ? text(language, "lesson.reply.none") : String.join("; ", cited))).append('\n');
    }

    private static void source(StringBuilder sb, KnowledgeLessonService.RevisionView revision,
                               String language) {
        List<String> parts = new ArrayList<>();
        if (revision.category() != null) {
            parts.add(text(language, "lesson.reply.source.category", revision.category()));
        }
        if (revision.sourceCommitSha() != null) {
            parts.add(text(language, "lesson.reply.source.commit",
                    shortSha(revision.sourceCommitSha())));
        }
        if (revision.recheckAfter() != null) {
            parts.add(text(language, "lesson.reply.source.recheck",
                    DAY.format(revision.recheckAfter())));
        }
        if (!parts.isEmpty()) {
            sb.append(text(language, "lesson.reply.source", String.join(" · ", parts)))
                    .append('\n');
        }
    }

    private static void validation(StringBuilder sb, KnowledgeLessonService.Validation validation,
                                   String language) {
        if (validation.valid()) {
            sb.append(text(language, "lesson.reply.validation.ok")).append('\n');
            return;
        }
        sb.append(text(language, "lesson.reply.validation.issues",
                String.join("; ", issues(validation, language)))).append('\n');
    }

    private static List<String> issues(KnowledgeLessonService.Validation validation,
                                       String language) {
        List<String> all = new ArrayList<>(validation.issues());
        for (String conflict : validation.conflicts()) {
            all.add(text(language, "lesson.reply.validation.conflict", conflict));
        }
        return all;
    }

    private static String evidenceLabel(KnowledgeLessonService.EvidenceView evidence,
                                        FeedbackLinks links, String language) {
        String reference = link(evidence.feedbackReference(), evidence.prNumber() == null ? null
                : links.comment(evidence.prNumber(), evidence.commentKind(), evidence.commentId()));
        StringBuilder sb = new StringBuilder(reference);
        if (evidence.prNumber() != null) {
            sb.append(" (").append(link("PR #" + evidence.prNumber(),
                    links.pullRequest(evidence.prNumber()))).append(')');
        }
        if (evidence.state() == null) {
            sb.append(" _(").append(text(language, "lesson.reply.deleted")).append(")_");
        } else if (!evidence.effective()) {
            String state = evidence.state().name().toLowerCase(Locale.ROOT);
            sb.append(" _(").append(evidence.supersededBy() == null ? state
                    : text(language, "lesson.reply.by", state, evidence.supersededBy()))
                    .append(")_");
        }
        return sb.toString();
    }

    /** Arguments go in as strings: MessageFormat would group a count of 1000 as {@code 1,000}. */
    private static String text(String language, String key, Object... args) {
        return LocalizedText.of(key, args).in(language);
    }

    private static KnowledgeLessonService.RevisionView revisionOf(KnowledgeLessonService.Detail detail,
                                                                  int revision) {
        return detail.revisions().stream().filter(view -> view.number() == revision).findFirst()
                .orElse(detail.summary().current());
    }

    private static void quote(StringBuilder sb, String text) {
        sb.append("> ").append(text.replace("\n", "\n> ")).append('\n');
    }

    private static String link(String text, String url) {
        return url == null ? text : "[" + text + "](" + url + ")";
    }

    private static String firstLine(String text) {
        int newline = text.indexOf('\n');
        String line = newline < 0 ? text : text.substring(0, newline);
        return line.length() <= 200 ? line : line.substring(0, 200) + "…";
    }

    private static String shortSha(String sha) {
        return sha.length() <= 12 ? sha : sha.substring(0, 12);
    }

    private static String capitalize(String text) {
        return text.isEmpty() ? text : Character.toUpperCase(text.charAt(0)) + text.substring(1);
    }
}
