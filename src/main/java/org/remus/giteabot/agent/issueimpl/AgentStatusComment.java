package org.remus.giteabot.agent.issueimpl;

import lombok.extern.slf4j.Slf4j;
import org.remus.giteabot.agent.model.ImplementationPlan;
import org.remus.giteabot.agent.tools.model.ToolResult;
import org.remus.giteabot.config.BotLanguages;
import org.remus.giteabot.repository.RepositoryApiClient;
import org.remus.giteabot.repository.model.CommentId;
import org.remus.giteabot.util.DataFences;
import org.remus.giteabot.util.TextSupport;
import org.remus.giteabot.util.UrlRedaction;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

/**
 * The coding agent's one status comment per run: created with the run's first work item and then
 * edited in place, so a run leaves one comment on the issue or pull request instead of one per
 * step. Each work item is appended to an activity list with its time.
 *
 * <p>Validation failures the agent fixes in a later round never appear. Only the failures of the
 * last failing validation round are kept, and they are shown once the run has ended without a
 * passing round after them: the errors the agent could not fix.</p>
 *
 * <p>Like the review progress comment, the status comment never affects the run: a provider error
 * while posting or editing it is logged and the run goes on. The fixed texts follow the bot's
 * response language (#689); the agent name stays English.</p>
 */
@Slf4j
public final class AgentStatusComment {

    /** The state shown in the comment's header. */
    public enum Status { RUNNING, COMPLETED, FAILED, CANCELLED }

    /** Activity entries kept in the comment; older ones collapse into one line. */
    static final int MAX_ENTRIES = 40;
    /** Characters of tool output shown for a validation error that was not fixed. */
    static final int MAX_OUTPUT_CHARS = 2000;
    /** Characters of a tool command shown in the comment. */
    private static final int MAX_COMMAND_CHARS = 120;

    private static final DateTimeFormatter DATE_TIME = DateTimeFormatter
            .ofPattern("yyyy-MM-dd HH:mm:ss 'UTC'", Locale.ROOT).withZone(ZoneOffset.UTC);
    private static final DateTimeFormatter TIME = DateTimeFormatter
            .ofPattern("HH:mm:ss", Locale.ROOT).withZone(ZoneOffset.UTC);

    private record Entry(Instant at, String text) {
    }

    private record Failure(ImplementationPlan.ToolRequest request, ToolResult result) {
    }

    private final RepositoryApiClient repositoryClient;
    private final String owner;
    private final String repo;
    private final Long targetNumber;
    private final boolean pullRequest;
    private final String language;
    private final Clock clock;
    private final List<Entry> entries = new ArrayList<>();
    private List<Failure> unresolvedFailures = List.of();
    private Instant startedAt;
    private Status status = Status.RUNNING;
    private CommentId commentId;
    /** Set once posting failed: the run goes on without a status comment. */
    private boolean unavailable;

    /**
     * @param targetNumber the issue or pull request the comment goes to
     * @param pullRequest  whether {@code targetNumber} is a pull request, whose comments some
     *                     providers keep apart from issue comments
     * @param language     the bot's response language code, {@code null} for English
     */
    public AgentStatusComment(RepositoryApiClient repositoryClient, String owner, String repo, Long targetNumber,
                              boolean pullRequest, String language, Clock clock) {
        this.repositoryClient = repositoryClient;
        this.owner = owner;
        this.repo = repo;
        this.targetNumber = targetNumber;
        this.pullRequest = pullRequest;
        this.language = language;
        this.clock = clock;
    }

    /** Appends a work item; the first one creates the comment. Blank text is ignored. */
    public synchronized void add(String markdown) {
        if (markdown == null || markdown.isBlank() || status != Status.RUNNING) {
            return;
        }
        Instant now = clock.instant();
        if (startedAt == null) {
            startedAt = now;
        }
        entries.add(new Entry(now, markdown.strip()));
        publish(now);
    }

    /**
     * Records the results of one round's validation tools: a round in which every tool passed is
     * logged and clears earlier failures; a round with a failure is not logged and becomes the
     * failure shown if no later round passes.
     */
    public synchronized void recordValidationRound(List<ImplementationPlan.ToolRequest> requests,
                                                   List<ToolResult> results) {
        if (requests.isEmpty()) {
            return;
        }
        List<Failure> failures = new ArrayList<>();
        for (int i = 0; i < requests.size(); i++) {
            if (!results.get(i).success()) {
                failures.add(new Failure(requests.get(i), results.get(i)));
            }
        }
        if (!failures.isEmpty()) {
            unresolvedFailures = List.copyOf(failures);
            return;
        }
        unresolvedFailures = List.of();
        add("✅ **" + text("notice.codingAgent.status.validationPassed") + "**: "
                + String.join(", ", requests.stream().map(AgentStatusComment::command).toList()));
    }

    /**
     * Logs that the finished changes were not validated.
     *
     * @param noValidationTools whether that is because the bot has no validation tools
     */
    public synchronized void recordNotValidated(boolean noValidationTools) {
        add("⚠️ **" + text("notice.codingAgent.status.notValidated") + "**: "
                + text(noValidationTools
                        ? "notice.codingAgent.status.notValidated.noTools"
                        : "notice.codingAgent.status.notValidated.nonePassed"));
    }

    /**
     * Ends the run: the header shows {@code finalStatus}, and validation errors no later round
     * fixed are shown. Without a comment (no work item was ever added) nothing is posted.
     */
    public synchronized void finish(Status finalStatus) {
        if (status != Status.RUNNING) {
            return;
        }
        status = finalStatus;
        if (commentId != null) {
            publish(clock.instant());
        }
    }

    /** Whether the run has posted its status comment. */
    public synchronized boolean posted() {
        return commentId != null;
    }

    private void publish(Instant now) {
        if (unavailable) {
            return;
        }
        String body = render(now);
        try {
            if (commentId == null) {
                commentId = pullRequest
                        ? repositoryClient.postPullRequestComment(owner, repo, targetNumber, body)
                        : repositoryClient.postIssueComment(owner, repo, targetNumber, body);
                if (commentId == null) {
                    unavailable = true;
                    log.warn("Status comment on #{} in {}/{} has no usable ID; continuing without updates",
                            targetNumber, owner, repo);
                }
            } else if (pullRequest) {
                repositoryClient.updatePullRequestComment(owner, repo, targetNumber, commentId, body);
            } else {
                repositoryClient.updateIssueComment(owner, repo, targetNumber, commentId, body);
            }
        } catch (RuntimeException e) {
            // Without a comment, retrying would post one per step: the noise this class removes.
            unavailable = commentId == null;
            log.warn("Could not {} the status comment on #{} in {}/{}; the run is unaffected: {}",
                    commentId == null ? "post" : "update", targetNumber, owner, repo, e.getMessage());
        }
    }

    String render(Instant now) {
        StringBuilder body = new StringBuilder("## 🤖 ")
                .append(text("notice.codingAgent.status.title", IssueNotificationService.AGENT_NAME))
                .append("\n\n**").append(text("notice.codingAgent.status.state")).append(":** ")
                .append(switch (status) {
                    case RUNNING -> "⏳ " + text("notice.codingAgent.status.running");
                    case COMPLETED -> "✅ " + text("notice.codingAgent.status.completed");
                    case FAILED -> "❌ " + text("notice.codingAgent.status.failed");
                    case CANCELLED -> "⏹️ " + text("notice.codingAgent.status.cancelled");
                })
                .append("  \n**").append(text("notice.codingAgent.status.started")).append(":** ")
                .append(DATE_TIME.format(startedAt))
                .append(" · **").append(text("notice.codingAgent.status.lastUpdate")).append(":** ")
                .append(TIME.format(now))
                .append(" · **").append(text("notice.codingAgent.status.elapsed")).append(":** ")
                .append(elapsed(Duration.between(startedAt, now)))
                .append("\n\n### ").append(text("notice.codingAgent.status.activity")).append("\n\n");
        int skipped = Math.max(0, entries.size() - MAX_ENTRIES);
        if (skipped > 0) {
            // The count goes in as text: MessageFormat would group it ("1,234").
            body.append("- _").append(text("notice.codingAgent.status.earlierEntries", String.valueOf(skipped)))
                    .append("_\n");
        }
        for (Entry entry : entries.subList(skipped, entries.size())) {
            body.append("- `").append(TIME.format(entry.at())).append("` ")
                    .append(entry.text().replace("\n", "\n  ")).append('\n');
        }
        if (status != Status.RUNNING && !unresolvedFailures.isEmpty()) {
            body.append("\n### ❌ ").append(text("notice.codingAgent.status.unresolvedValidation")).append("\n");
            for (Failure failure : unresolvedFailures) {
                body.append("\n**`").append(command(failure.request())).append("`** — ")
                        .append(text("notice.codingAgent.exitCode", String.valueOf(failure.result().exitCode())))
                        .append("\n\n");
                String output = failureText(failure.result());
                if (!output.isEmpty()) {
                    DataFences.append(body, "", UrlRedaction.redactAll(output));
                }
            }
        }
        return body.toString().stripTrailing();
    }

    /**
     * The error message and the output of a failed tool, cut to its last
     * {@value #MAX_OUTPUT_CHARS} characters: build tools report the failure at the end.
     */
    private String failureText(ToolResult result) {
        String text = String.join("\n", Stream.of(result.error(), result.output())
                .filter(part -> part != null && !part.isBlank())
                .map(String::strip)
                .toList());
        if (text.length() <= MAX_OUTPUT_CHARS) {
            return text;
        }
        int start = text.length() - MAX_OUTPUT_CHARS;
        if (Character.isLowSurrogate(text.charAt(start))) {
            start++;
        }
        return "... (" + text("notice.codingAgent.truncated") + ")\n" + text.substring(start);
    }

    private static String elapsed(Duration elapsed) {
        StringBuilder text = new StringBuilder();
        if (elapsed.toHours() > 0) {
            text.append(elapsed.toHours()).append("h ");
        }
        if (elapsed.toMinutes() > 0) {
            text.append(elapsed.toMinutesPart()).append("m ");
        }
        return text.append(elapsed.toSecondsPart()).append('s').toString();
    }

    /** The tool call as a one-line command, without URL credentials. */
    private static String command(ImplementationPlan.ToolRequest request) {
        String args = request.getArgs() == null || request.getArgs().isEmpty()
                ? "" : " " + String.join(" ", request.getArgs());
        return TextSupport.abbreviate(UrlRedaction.redactAll(request.getTool() + args), MAX_COMMAND_CHARS)
                .replace("`", "'");
    }

    private String text(String key, Object... args) {
        return BotLanguages.text(language, key, args);
    }
}
