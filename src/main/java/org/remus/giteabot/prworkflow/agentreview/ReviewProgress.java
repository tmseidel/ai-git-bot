package org.remus.giteabot.prworkflow.agentreview;

import lombok.extern.slf4j.Slf4j;
import org.remus.giteabot.agent.loop.AgentLoop;
import org.remus.giteabot.agent.loop.AgentRunContext.ProgressUpdate;
import org.remus.giteabot.config.BotLanguages;
import org.remus.giteabot.repository.RepositoryApiClient;
import org.remus.giteabot.repository.model.CommentId;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.function.Consumer;

/**
 * Owns one run's optional progress comment without changing the review outcome. The comment's fixed
 * texts are in the bot's response language (#680), English when it is not set.
 */
@Slf4j
final class ReviewProgress implements Consumer<ProgressUpdate> {

    /** How the tracked run ended, shown as the comment's last activity. */
    enum Status { COMPLETED, FAILED, CANCELLED }

    /** Activity updates are at least 15 seconds apart; the first activity and terminal state are immediate. */
    private static final Duration UPDATE_INTERVAL = Duration.ofSeconds(15);
    /** Uses an explicit UTC timezone and omits fractional seconds for readability. */
    private static final DateTimeFormatter TIMESTAMP = DateTimeFormatter
            .ofPattern("yyyy-MM-dd HH:mm:ss 'UTC'", Locale.ROOT).withZone(ZoneOffset.UTC);

    private final RepositoryApiClient repositoryClient;
    private final String owner;
    private final String repo;
    private final Long prNumber;
    private final Clock clock;
    private final Instant startedAt;
    private final String language;
    private CommentId commentId;
    private Instant lastActivityAt;
    private boolean sawToolActivity;
    private String activity;
    private int round;
    private int completedToolCalls;

    ReviewProgress(RepositoryApiClient repositoryClient, String owner, String repo, Long prNumber, Clock clock) {
        this(repositoryClient, owner, repo, prNumber, clock, null);
    }

    /**
     * @param language the bot's response language code, {@code null} for English
     */
    ReviewProgress(RepositoryApiClient repositoryClient, String owner, String repo, Long prNumber, Clock clock,
                   String language) {
        this.repositoryClient = repositoryClient;
        this.owner = owner;
        this.repo = repo;
        this.prNumber = prNumber;
        this.clock = clock;
        this.startedAt = clock.instant();
        this.language = language;
        this.activity = text("preparing");
    }

    void start() {
        try {
            commentId = repositoryClient.postPullRequestComment(owner, repo, prNumber,
                    render(clock.instant()));
            if (commentId == null) {
                log.warn("Progress comment for PR #{} in {}/{} has no usable ID; continuing without progress",
                        prNumber, owner, repo);
            }
        } catch (RuntimeException e) {
            log.warn("Could not create progress comment for PR #{} in {}/{}; continuing without progress",
                    prNumber, owner, repo, e);
        }
    }

    @Override
    public void accept(ProgressUpdate update) {
        if (commentId == null) {
            return;
        }
        // The generic loop reports its placeholder in English; the review strategy reports its
        // activities in the bot's language already.
        activity = AgentLoop.WAITING_FOR_MODEL.equals(update.activity())
                ? text("waitingForModel") : update.activity();
        round = update.round();
        completedToolCalls += update.completedToolCalls();
        Instant now = clock.instant();
        // The loop reports "Waiting for model" before every AI call, so an interval that throttles
        // the first real tool round would leave the comment on that placeholder until the run ends.
        // The first round that actually completed tool calls always writes; after that the interval
        // applies, which keeps a fast round from rewriting the comment several times a second.
        boolean firstToolActivity = update.completedToolCalls() > 0 && !sawToolActivity;
        if (lastActivityAt != null && !firstToolActivity
                && Duration.between(lastActivityAt, now).compareTo(UPDATE_INTERVAL) < 0) {
            return;
        }
        if (update.completedToolCalls() > 0) {
            sawToolActivity = true;
        }
        lastActivityAt = now;
        updateComment(now);
    }

    void finish(boolean success) {
        finish(success ? Status.COMPLETED : Status.FAILED);
    }

    void finish(Status status) {
        if (commentId != null) {
            activity = text(switch (status) {
                case COMPLETED -> "completed";
                case FAILED -> "failed";
                case CANCELLED -> "cancelled";
            });
            updateComment(clock.instant());
        }
    }

    private void updateComment(Instant now) {
        try {
            repositoryClient.updatePullRequestComment(owner, repo, prNumber, commentId, render(now));
        } catch (RuntimeException e) {
            log.warn("Could not update progress comment {} for PR #{} in {}/{}; review result is unaffected",
                    commentId, prNumber, owner, repo, e);
        }
    }

    private String render(Instant now) {
        StringBuilder body = new StringBuilder("## 🤖 ").append(text("title")).append("\n\n");
        // The number goes in as text: MessageFormat would group it ("PR #1,234").
        body.append(text("tracking", String.valueOf(prNumber))).append("\n\n")
                .append("- ").append(text("latestActivity")).append(": ").append(activity)
                .append("\n- ").append(text("rounds")).append(": ").append(round)
                .append(" · ").append(text("toolCalls")).append(": ").append(completedToolCalls);
        Duration elapsed = Duration.between(startedAt, now);
        body.append("\n- ").append(text("started")).append(": ").append(TIMESTAMP.format(startedAt))
                .append("\n- ").append(text("elapsed")).append(": ");
        if (elapsed.toHours() > 0) {
            body.append(elapsed.toHours()).append("h ");
        }
        if (elapsed.toMinutes() > 0) {
            body.append(elapsed.toMinutesPart()).append("m ");
        }
        return body.append(elapsed.toSecondsPart()).append("s · ").append(text("lastUpdate")).append(": ")
                .append(TIMESTAMP.format(now)).toString();
    }

    private String text(String key, Object... args) {
        return BotLanguages.text(language, "review.progress." + key, args);
    }
}
