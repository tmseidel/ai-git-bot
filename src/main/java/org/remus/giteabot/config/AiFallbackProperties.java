package org.remus.giteabot.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * Fallback AI integrations (#767): when a provider reports that the account behind an
 * integration has no credit left, its calls go to the integration's fallback for
 * {@link #cooldown}; after that the integration is tried again, so the bot returns to it by
 * itself once the credit is topped up.
 */
@Data
@Component
@ConfigurationProperties(prefix = "ai-fallback")
public class AiFallbackProperties {

    /** How long calls skip an integration whose credit ran out before it is tried again. */
    private Duration cooldown = Duration.ofMinutes(30);
}
