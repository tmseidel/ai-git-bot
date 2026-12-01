package org.remus.giteabot.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.http.client.HttpComponentsClientHttpRequestFactoryBuilder;
import org.springframework.boot.http.client.autoconfigure.ClientHttpRequestFactoryBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Sizes the connection pool of the Apache HttpClient behind the auto-configured
 * {@code RestClient}s of the AI and Git providers.
 *
 * <p>Every such {@code RestClient} gets its own HttpClient and pool, so the size applies per client:
 * per AI or Git integration (all OpenRouter integrations share one). HttpClient's default is 5
 * connections per host, which would cap the parallel AI calls of an integration at 5. The pool is
 * meant to be large enough never to limit anything; an AI integration's parallel worker limit is
 * what limits the load on a provider.</p>
 */
@Configuration(proxyBeanMethods = false)
public class HttpClientPoolConfig {

    @Bean
    ClientHttpRequestFactoryBuilderCustomizer<HttpComponentsClientHttpRequestFactoryBuilder> httpClientPoolCustomizer(
            @Value("${http.client.max-connections}") int maxConnections) {
        // A client talks to one provider host, so the per-host and the total limit are the same.
        return builder -> builder.withConnectionManagerCustomizer(pool -> pool
                .setMaxConnPerRoute(maxConnections)
                .setMaxConnTotal(maxConnections));
    }
}
