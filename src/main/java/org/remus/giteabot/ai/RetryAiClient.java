package org.remus.giteabot.ai;

import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.remus.giteabot.ai.model.AiMessage;
import org.remus.giteabot.ai.model.ChatTurn;
import org.remus.giteabot.ai.model.StopReason;
import org.remus.giteabot.ai.model.ToolDescriptor;
import org.remus.giteabot.config.AiRetryProperties;
import org.remus.giteabot.util.NumberSupport;
import org.springframework.http.HttpHeaders;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClientResponseException;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Random;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Decorator around an {@link AiClient} that retries provider-side overload
 * failures (HTTP 503/529, {@code "status": "UNAVAILABLE"}, {@code overloaded},
 * "high demand") with exponential backoff and jitter, and reports every
 * scheduled retry to a {@link ProviderRetryNotifier} so the affected pull
 * request or issue learns when the next attempt happens.
 *
 * <p>A failed response that carries a {@code Retry-After} header (any 4xx/5xx — typically a rate
 * limit, HTTP 429) is retried too, and the header decides the wait instead of the backoff plan:
 * clamped to {@code ai-retry.max-delay}, and jittered only upwards so it is never earlier than asked. A 429 without the
 * header (e.g. an exhausted quota) is still not retried.</p>
 *
 * <p>It also feeds the audit log, because it is the one place that sees both levels: each call
 * through it is one logical AI call, which starts the next round of the current {@link AuditRun}
 * ({@link AiAuditContext#beginCall()}), and each request it sends to the provider, retries
 * included, is one attempt reported to the {@link AiAuditRecorder} with its outcome.</p>
 *
 * <p>The wait happens in place on the calling thread. Workflow webhooks run on
 * virtual threads by default, so a bounded backoff does not occupy an OS thread; the
 * affected run simply takes longer. Every other failure — authentication,
 * prompt-too-long, malformed payloads — is rethrown immediately, because those
 * are handled (or not retried) elsewhere.</p>
 */
@Slf4j
public class RetryAiClient implements AiClient {

    /** Injectable wait so tests can assert the backoff without sleeping. */
    @FunctionalInterface
    public interface Sleeper {
        void sleep(long millis) throws InterruptedException;
    }

    /**
     * -- GETTER --
     *  Returns the wrapped provider-specific client.
     */
    @Getter
    private final AiClient delegate;

    private final AiRetryProperties properties;
    private final ProviderRetryNotifier notifier;
    private final AiAuditRecorder recorder;
    private final Sleeper sleeper;
    private final Random random;

    public RetryAiClient(AiClient delegate, AiRetryProperties properties,
                         ProviderRetryNotifier notifier, AiAuditRecorder recorder) {
        this(delegate, properties, notifier, recorder, Thread::sleep, new Random());
    }

    RetryAiClient(AiClient delegate, AiRetryProperties properties, ProviderRetryNotifier notifier,
                  AiAuditRecorder recorder, Sleeper sleeper, Random random) {
        this.delegate = delegate;
        this.properties = properties;
        this.notifier = notifier;
        this.recorder = recorder;
        this.sleeper = sleeper;
        this.random = random;
    }

    @Override
    public String submitReviewPrompt(String systemPrompt, String modelOverride, String userMessage) {
        return withRetry(() -> delegate.submitReviewPrompt(systemPrompt, modelOverride, userMessage), result -> null);
    }

    @Override
    public String chat(List<AiMessage> conversationHistory, String newUserMessage,
                       String systemPrompt, String modelOverride) {
        return withRetry(() -> delegate.chat(conversationHistory, newUserMessage,
                systemPrompt, modelOverride), result -> null);
    }

    @Override
    public String chat(List<AiMessage> conversationHistory, String newUserMessage,
                       String systemPrompt, String modelOverride, Integer maxTokensOverride) {
        return withRetry(() -> delegate.chat(conversationHistory, newUserMessage,
                systemPrompt, modelOverride, maxTokensOverride), result -> null);
    }

    @Override
    public ChatTurn chatWithTools(List<AiMessage> conversationHistory,
                                  String newUserMessage,
                                  List<ToolDescriptor> tools,
                                  String systemPrompt,
                                  String modelOverride,
                                  Integer maxTokensOverride) {
        return withRetry(() -> delegate.chatWithTools(conversationHistory, newUserMessage,
                tools, systemPrompt, modelOverride, maxTokensOverride), ChatTurn::stopReason);
    }

    @Override
    public boolean supportsNativeTools() {
        return delegate.supportsNativeTools();
    }

    @Override
    public boolean isPromptTooLongError(HttpClientErrorException e) {
        return delegate.isPromptTooLongError(e);
    }

    @Override
    public boolean isProviderUnavailableError(Throwable error) {
        return delegate.isProviderUnavailableError(error);
    }

    @Override
    public String getModel() {
        return delegate.getModel();
    }

    /**
     * One logical call: starts the next audit round, then sends the request, repeating it while
     * the provider is unavailable. Every request is reported as an attempt.
     *
     * @param stopReason why the model stopped, read from a successful result; {@code null} for
     *                   text-only calls that do not expose it
     */
    private <T> T withRetry(Supplier<T> call, Function<T, StopReason> stopReason) {
        AiAuditContext.beginCall();
        int maxAttempts = Math.max(1, properties.getMaxAttempts());
        // Mutable: a Retry-After header replaces the planned wait of its attempt, so the notices
        // report the waits that were actually used.
        List<Duration> plannedDelays = plannedDelays(maxAttempts);
        for (int attempt = 1; ; attempt++) {
            recorder.attemptStarted();
            try {
                T result = call.get();
                recorder.attemptSucceeded(result != null ? stopReason.apply(result) : null);
                return result;
            } catch (RuntimeException e) {
                recorder.attemptFailed(e);
                Optional<Duration> retryAfter = retryAfter(e);
                if (!properties.isEnabled() || !(retryAfter.isPresent() || delegate.isProviderUnavailableError(e))) {
                    throw e;
                }
                String reason = retryAfter.isPresent() ? "asked to retry later (Retry-After)" : "unavailable";
                if (attempt >= maxAttempts) {
                    log.warn("AI provider {} — giving up after {} attempt(s){}: {}",
                            reason, attempt, labelSuffix(), e.getMessage());
                    notifier.retriesExhausted(new ProviderRetryNotifier.Event(attempt, maxAttempts,
                            null, null, List.copyOf(plannedDelays), e, retryAfter.isPresent()));
                    throw e;
                }
                plannedDelays.set(attempt - 1, retryAfter.orElse(plannedDelays.get(attempt - 1)));
                Duration delay = withJitter(plannedDelays.get(attempt - 1), retryAfter.isPresent());
                Instant nextAttemptAt = Instant.now().plus(delay);
                log.warn("AI provider {} — attempt {}/{} failed{}, retrying at {} (in {}ms): {}",
                        reason, attempt, maxAttempts, labelSuffix(), nextAttemptAt, delay.toMillis(), e.getMessage());
                notifier.retryScheduled(new ProviderRetryNotifier.Event(attempt, maxAttempts,
                        delay, nextAttemptAt, List.copyOf(plannedDelays), e, retryAfter.isPresent()));
                try {
                    sleeper.sleep(delay.toMillis());
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw e;
                }
            }
        }
    }

    /**
     * The wait a failed response asks for in its {@code Retry-After} header, clamped to
     * {@code max-delay} (some providers announce waits of hours); empty when {@code error} is not an
     * HTTP error response or carries no valid header. Providers send it with rate limits (HTTP 429)
     * and overloads (e.g. 503), so any error response counts. Only the delta-seconds form is read:
     * the AI providers do not use the HTTP-date form of RFC 9110.
     */
    private Optional<Duration> retryAfter(Throwable error) {
        if (!(error instanceof RestClientResponseException http) || http.getResponseHeaders() == null) {
            return Optional.empty();
        }
        int seconds = NumberSupport.toInt(http.getResponseHeaders().getFirst(HttpHeaders.RETRY_AFTER), -1);
        if (seconds < 0) {
            return Optional.empty();
        }
        Duration wait = Duration.ofSeconds(seconds);
        return Optional.of(wait.compareTo(properties.getMaxDelay()) > 0 ? properties.getMaxDelay() : wait);
    }

    /** Un-jittered backoff plan: {@code initialDelay * multiplier^attempt}, capped at {@code maxDelay}. */
    List<Duration> plannedDelays(int maxAttempts) {
        List<Duration> delays = new ArrayList<>(Math.max(0, maxAttempts - 1));
        for (int i = 1; i < maxAttempts; i++) {
            double grown = properties.getInitialDelay().toMillis() * Math.pow(properties.getMultiplier(), i - 1.0);
            delays.add(Duration.ofMillis((long) Math.min(grown, properties.getMaxDelay().toMillis())));
        }
        return delays;
    }

    /**
     * {@code base} spread by the configured jitter share. The backoff plan spreads both ways
     * ({@code base * (1 ± jitter)}); a {@code Retry-After} wait only upwards ({@code notEarlier}), so
     * the next attempt never comes earlier than the provider asked, while calls throttled together
     * still do not all return in the same instant.
     */
    private Duration withJitter(Duration base, boolean notEarlier) {
        double jitter = Math.clamp(properties.getJitter(), 0.0, 1.0);
        double offset = notEarlier ? random.nextDouble() : random.nextDouble() * 2.0 - 1.0;
        return Duration.ofMillis((long) (base.toMillis() * (1.0 + offset * jitter)));
    }

    private static String labelSuffix() {
        AiRetryContext.Notice notice = AiRetryContext.notice();
        return notice == null ? "" : " (workflow '" + notice.label() + "')";
    }
}
