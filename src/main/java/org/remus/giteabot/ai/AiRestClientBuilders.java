package org.remus.giteabot.ai;

import org.apache.hc.client5.http.impl.classic.HttpClientBuilder;
import org.springframework.boot.http.client.ClientHttpRequestFactoryBuilder;
import org.springframework.boot.http.client.HttpClientSettings;
import org.springframework.boot.http.client.HttpComponentsClientHttpRequestFactoryBuilder;
import org.springframework.boot.http.client.HttpRedirects;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/**
 * Hands out the {@link RestClient.Builder}s the AI providers build their clients from: the
 * application's builder (message converters, customizers, timeouts, connection pool), with the
 * Apache HttpClient's own automatic retries switched off.
 *
 * <p>By default HttpClient silently repeats a request once when it is answered with HTTP 429 or
 * 503, after the time the {@code Retry-After} header names (not clamped) or one second.
 * {@link RetryAiClient} already retries these failures, with backoff, jitter and a clamped
 * {@code Retry-After}, and records every attempt in the audit log and on the workflow run page. A
 * retry inside HttpClient is invisible to it and doubles the requests per attempt, so the AI
 * clients leave retrying to {@link RetryAiClient} alone. The Git provider clients keep
 * HttpClient's default: they have no retry layer of their own.</p>
 *
 * <p>Every call returns a builder with a new request factory, so each AI client built from it keeps
 * its own connection pool.</p>
 *
 * <p>The builders time every exchange with the provider ({@link ProviderExchangeTimer}): the model
 * time recorded for an attempt is the time spent waiting for the provider, without the bot's own
 * bookkeeping around the request.</p>
 */
@Component
public class AiRestClientBuilders {

    /**
     * The application's builder, cloned per call: a new application builder would build a request
     * factory, and with it an HttpClient, only for it to be replaced.
     */
    private final RestClient.Builder template;
    private final ClientHttpRequestFactoryBuilder<?> requestFactoryBuilder;
    private final HttpClientSettings settings;

    public AiRestClientBuilders(RestClient.Builder applicationBuilder,
                                ClientHttpRequestFactoryBuilder<?> requestFactoryBuilder,
                                HttpClientSettings settings) {
        this.template = applicationBuilder;
        this.requestFactoryBuilder = withoutAutomaticRetries(requestFactoryBuilder);
        this.settings = settings;
    }

    /** Returns a new builder that follows redirects as configured for the application. */
    public RestClient.Builder builder() {
        return builder(settings.redirects());
    }

    /** Returns a new builder with the given redirect handling. */
    public RestClient.Builder builder(HttpRedirects redirects) {
        return template.clone()
                .requestFactory(new ProviderExchangeTimer(requestFactoryBuilder.build(settings.withRedirects(redirects))));
    }

    /**
     * Switches HttpClient's automatic retries off. Other HTTP clients (e.g. the JDK's) do not retry
     * on their own, so their builders are returned unchanged.
     */
    static ClientHttpRequestFactoryBuilder<?> withoutAutomaticRetries(ClientHttpRequestFactoryBuilder<?> builder) {
        return builder instanceof HttpComponentsClientHttpRequestFactoryBuilder httpComponents
                ? httpComponents.withHttpClientCustomizer(HttpClientBuilder::disableAutomaticRetries)
                : builder;
    }
}
