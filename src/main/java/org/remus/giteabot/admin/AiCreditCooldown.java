package org.remus.giteabot.admin;

import org.remus.giteabot.config.AiFallbackProperties;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * Remembers which AI integrations recently reported exhausted credit, so their calls go straight
 * to the fallback integration for {@code ai-fallback.cooldown} instead of failing first each time.
 *
 * <p>In memory only: after a restart every integration is tried once again, which costs one
 * refused request. A cool-down belongs to one saved version of the integration ({@code updatedAt}):
 * once an operator saves it (for example with a new key), it is tried again at once.</p>
 */
@Component
public class AiCreditCooldown {

    private record Entry(long version, Instant until) {}

    private final AiFallbackProperties properties;
    private final Clock clock;
    private final ConcurrentMap<Long, Entry> exhausted = new ConcurrentHashMap<>();

    @Autowired
    public AiCreditCooldown(AiFallbackProperties properties) {
        this(properties, Clock.systemUTC());
    }

    AiCreditCooldown(AiFallbackProperties properties, Clock clock) {
        this.properties = properties;
        this.clock = clock;
    }

    /** Starts the cool-down of the integration {@code id} as saved at {@code version}. */
    public void markExhausted(long id, long version) {
        exhausted.put(id, new Entry(version, clock.instant().plus(properties.getCooldown())));
    }

    /** Whether calls of the integration {@code id}, saved at {@code version}, should skip it for now. */
    public boolean isCoolingDown(long id, long version) {
        Entry entry = exhausted.get(id);
        if (entry == null) {
            return false;
        }
        if (entry.version() != version || !clock.instant().isBefore(entry.until())) {
            exhausted.remove(id, entry);
            return false;
        }
        return true;
    }

    /** The configured cool-down, for log messages. */
    public Duration cooldown() {
        return properties.getCooldown();
    }
}
