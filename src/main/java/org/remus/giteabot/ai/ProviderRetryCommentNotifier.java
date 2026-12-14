package org.remus.giteabot.ai;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.remus.giteabot.config.AiRetryProperties;
import org.remus.giteabot.config.BotLanguages;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;

/**
 * Default {@link ProviderRetryNotifier}: posts the retry schedule (and the
 * final exhaustion report) as a comment on the pull request or issue that the
 * running workflow belongs to.
 *
 * <p>A retry is announced only once {@value #FIRST_ANNOUNCED_FAILED_ATTEMPT} attempts have failed:
 * the first waits are seconds long and usually end the hiccup, so announcing them would leave a
 * comment for every brief rate limit. Every attempt is still logged and recorded on the workflow
 * run page. Exhaustion is always reported.</p>
 *
 * <p>Commenting is best-effort — a failing comment API never affects the
 * retry. Without an {@link AiRetryContext} notice on the thread, notices are
 * only logged at debug level by {@link RetryAiClient}.</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ProviderRetryCommentNotifier implements ProviderRetryNotifier {

    private static final DateTimeFormatter TIMESTAMP =
            DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss 'UTC'", Locale.ROOT)
                    .withZone(ZoneOffset.UTC);

    private static final int MAX_ERROR_CHARS = 500;

    /** The failed attempt from which on a scheduled retry is announced. */
    static final int FIRST_ANNOUNCED_FAILED_ATTEMPT = 4;

    private final AiRetryProperties properties;

    @Override
    public void retryScheduled(Event event) {
        if (event.attempt() < FIRST_ANNOUNCED_FAILED_ATTEMPT) {
            return;
        }
        AiRetryContext.State state = AiRetryContext.state();
        if (state == null || !state.claimScheduledNotice(properties.getNoticeCooldown(), Instant.now())) {
            return;
        }
        post(state.notice, scheduledBody(state.notice, event));
    }

    @Override
    public void retriesExhausted(Event event) {
        AiRetryContext.State state = AiRetryContext.state();
        if (state == null || !state.claimExhaustedNotice()) {
            return;
        }
        post(state.notice, exhaustedBody(state.notice, event));
    }

    private void post(AiRetryContext.Notice notice, String body) {
        try {
            notice.sink().post(body);
        } catch (RuntimeException e) {
            log.warn("Failed to post provider-retry notice for workflow '{}': {}",
                    notice.label(), e.getMessage());
        }
    }

    /** The notice in the bot's response language (#688); the provider error and the workflow key stay as they are. */
    private String scheduledBody(AiRetryContext.Notice notice, Event event) {
        String language = notice.language();
        Instant next = event.nextAttemptAt();
        return "⏳ **" + BotLanguages.text(language, "notice.retry.scheduled.title") + "**\n\n"
                + BotLanguages.text(language, "notice.retry.scheduled.paused") + "\n\n"
                + "- " + BotLanguages.text(language, "notice.retry.scheduled.nextAttempt",
                        String.valueOf(event.attempt() + 1), String.valueOf(event.maxAttempts()),
                        TIMESTAMP.format(next), String.valueOf(delaySeconds(event.delay()))) + "\n"
                + "- " + waitOrigin(event, language) + "\n"
                + "- " + BotLanguages.text(language, "notice.retry.providerError",
                        "`" + snippet(event.error(), language) + "`") + "\n\n"
                + workflowLine(notice);
    }

    /**
     * Where the wait comes from. After a {@code Retry-After} header the backoff plan does not
     * apply — every later wait follows the provider's next header as well — so the notice names the
     * provider's request instead of showing a plan that will not be used.
     */
    private static String waitOrigin(Event event, String language) {
        return event.providerRequestedDelay()
                ? BotLanguages.text(language, "notice.retry.scheduled.providerRequested")
                : BotLanguages.text(language, "notice.retry.scheduled.backoff",
                        schedule(event.plannedDelays(), language));
    }

    private String exhaustedBody(AiRetryContext.Notice notice, Event event) {
        String language = notice.language();
        return "⚠️ **" + BotLanguages.text(language, "notice.retry.exhausted.title") + "**\n\n"
                + BotLanguages.text(language, "notice.retry.exhausted.attempts",
                        String.valueOf(event.attempt()), schedule(event.plannedDelays(), language),
                        TIMESTAMP.format(Instant.now())) + "\n\n"
                + "```\n" + snippet(event.error(), language) + "\n```\n\n"
                + BotLanguages.text(language, "notice.retry.exhausted.next") + "\n\n"
                + workflowLine(notice);
    }

    private static String workflowLine(AiRetryContext.Notice notice) {
        return "_" + BotLanguages.text(notice.language(), "notice.retry.workflow", "`" + notice.label() + "`") + "_\n";
    }

    /**
     * The wait {@link RetryAiClient} actually sleeps for this attempt. Taken from the
     * event instead of recomputed from the clock, so a slow comment API can never make
     * the notice promise a shorter pause than the one that is really scheduled.
     */
    private static long delaySeconds(Duration delay) {
        return delay == null ? 0 : Math.max(0, delay.toSeconds());
    }

    /** Renders the backoff plan, e.g. {@code 10s → 20s → 40s → 60s}. */
    static String schedule(List<Duration> delays) {
        return schedule(delays, null);
    }

    /** The backoff plan; only the text for a single attempt depends on the language. */
    static String schedule(List<Duration> delays, String language) {
        if (delays == null || delays.isEmpty()) {
            return BotLanguages.text(language, "notice.retry.singleAttempt");
        }
        return delays.stream().map(ProviderRetryCommentNotifier::human)
                .reduce((a, b) -> a + " → " + b).orElse("");
    }

    private static String human(Duration delay) {
        long seconds = delay.toSeconds();
        if (seconds > 0 && seconds % 60 == 0) {
            return (seconds / 60) + "m";
        }
        return seconds + "s";
    }

    /** Single-line, Markdown-safe excerpt of the provider error. */
    static String snippet(Throwable error) {
        return snippet(error, null);
    }

    /** The excerpt; only the filler for a missing error depends on the language. */
    static String snippet(Throwable error, String language) {
        if (error == null || error.getMessage() == null || error.getMessage().isBlank()) {
            return error == null
                    ? BotLanguages.text(language, "notice.retry.unknownError")
                    : error.getClass().getSimpleName();
        }
        String flat = error.getMessage().replace('\n', ' ').replace('\r', ' ').replace('`', '\'').strip();
        return flat.length() <= MAX_ERROR_CHARS ? flat : flat.substring(0, MAX_ERROR_CHARS - 1) + "…";
    }
}
