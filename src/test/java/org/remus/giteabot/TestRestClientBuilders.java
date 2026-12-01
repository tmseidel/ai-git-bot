package org.remus.giteabot;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.web.client.RestClient;

/**
 * Test helper standing in for the {@code ObjectProvider<RestClient.Builder>} Spring injects into the
 * AI and repository provider metadata, so they can be constructed without an application context.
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
}
