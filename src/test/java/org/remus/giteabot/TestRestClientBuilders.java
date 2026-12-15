package org.remus.giteabot;

import org.remus.giteabot.ai.AiRestClientBuilders;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.http.client.ClientHttpRequestFactoryBuilder;
import org.springframework.boot.http.client.HttpClientSettings;
import org.springframework.boot.http.client.HttpRedirects;
import org.springframework.web.client.RestClient;

/**
 * Test helper standing in for the {@code ObjectProvider<RestClient.Builder>} Spring injects into the
 * repository provider metadata, and the {@link AiRestClientBuilders} it injects into the AI provider
 * metadata, so they can be constructed without an application context.
 */
public final class TestRestClientBuilders {

    private TestRestClientBuilders() {
    }

    /** Returns a provider handing out a fresh {@link RestClient#builder()} on every call. */
    public static ObjectProvider<RestClient.Builder> fresh() {
        return new ObjectProvider<>() {
            @Override
            public RestClient.Builder getObject() {
                return RestClient.builder();
            }
        };
    }

    /** Returns a provider always handing out the given builder, e.g. one bound to a mock server. */
    public static ObjectProvider<RestClient.Builder> of(RestClient.Builder builder) {
        return new ObjectProvider<>() {
            @Override
            public RestClient.Builder getObject() {
                return builder;
            }
        };
    }

    /** Returns AI builders based on a plain {@link RestClient#builder()}, with a real request factory. */
    public static AiRestClientBuilders aiFresh() {
        return new AiRestClientBuilders(RestClient.builder(), ClientHttpRequestFactoryBuilder.detect(),
                HttpClientSettings.defaults());
    }

    /**
     * Returns AI builders always handing out the given builder as it is, keeping its request
     * factory, e.g. one bound to a mock server.
     */
    public static AiRestClientBuilders aiOf(RestClient.Builder builder) {
        return new AiRestClientBuilders(builder, ClientHttpRequestFactoryBuilder.detect(),
                HttpClientSettings.defaults()) {
            @Override
            public RestClient.Builder builder() {
                return builder;
            }

            @Override
            public RestClient.Builder builder(HttpRedirects redirects) {
                return builder;
            }
        };
    }
}
