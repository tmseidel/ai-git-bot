package org.remus.giteabot.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

import java.util.Optional;
import java.util.regex.Pattern;

/**
 * The externally reachable base URL of the bot ({@code app.public-url}, env {@code APP_PUBLIC_URL}),
 * without a trailing slash. A value that is not a plain {@code http(s)} base URL fails the startup:
 * guessing what was meant could hand a wrong address to Git providers and CI.
 */
@Component
public class PublicUrl {

    /** Protocol, host name or bracketed IPv6 address, optional port and path; no user info, query or fragment. */
    private static final Pattern BASE_URL = Pattern.compile(
            "https?://([^/\\s?#@:\\[\\]]+|\\[[0-9a-f:.]+])(:\\d{1,5})?(/[^\\s?#]*)?", Pattern.CASE_INSENSITIVE);
    private static final String WEBHOOK_PATH = "/api/webhook/";

    private final String url;

    public PublicUrl(@Value("${app.public-url:}") String configuredUrl) {
        String trimmed = configuredUrl.trim();
        if (!trimmed.isEmpty() && (!BASE_URL.matcher(trimmed).matches() || trimmed.contains(WEBHOOK_PATH))) {
            // The value is left out: a pasted webhook URL or user info would put a secret into the log.
            throw new IllegalStateException("""
                    Invalid app.public-url (APP_PUBLIC_URL): it must be the base URL of the bot, starting with \
                    http:// or https:// and without user info, query, fragment or webhook path, \
                    for example https://bot.example.com""");
        }
        this.url = trimmed.replaceAll("/+$", "");
    }

    /** The configured URL, or empty when none is set. */
    public Optional<String> configured() {
        return url.isEmpty() ? Optional.empty() : Optional.of(url);
    }

    /**
     * The configured URL, or else the address of the current request. Behind a TLS-terminating
     * reverse proxy the latter may not be what external clients must use.
     */
    public String orCurrentRequest() {
        return configured().orElseGet(() -> ServletUriComponentsBuilder.fromCurrentContextPath().toUriString());
    }
}
