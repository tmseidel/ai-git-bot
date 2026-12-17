package org.remus.giteabot.mcpserver;

import lombok.RequiredArgsConstructor;
import org.remus.giteabot.config.AiUsageProperties;
import org.remus.giteabot.mcpserver.entity.McpAccessToken;
import org.remus.giteabot.mcpserver.entity.McpServerSettings;
import org.remus.giteabot.mcpserver.model.McpServerStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Optional;

/**
 * Who may use the read-only MCP server for workflow-run usage data, and whether it answers at
 * all: the on/off switch and the per-admin access tokens. Changes apply to the next request; no
 * restart is needed.
 */
@Service
@RequiredArgsConstructor
public class McpServerAccessService {

    /** Prefix of every token, so a leaked one is recognisable (and cheap to reject when it is not one). */
    static final String TOKEN_PREFIX = "agb_mcp_";

    private static final int TOKEN_BYTES = 32;
    private static final int MAX_OWNER_LENGTH = 255;

    private final McpServerSettingsRepository settingsRepository;
    private final McpAccessTokenRepository tokenRepository;
    private final AiUsageProperties usageProperties;
    private final SecureRandom random = new SecureRandom();

    /** Whether the MCP server answers; off until an admin enables it. */
    @Transactional(readOnly = true)
    public boolean isEnabled() {
        return settingsRepository.findById(McpServerSettings.SINGLETON_ID)
                .map(McpServerSettings::isEnabled)
                .orElse(false);
    }

    /** Switches the MCP server on or off. */
    @Transactional
    public void setEnabled(boolean enabled, String admin) {
        McpServerSettings settings = settingsRepository.findById(McpServerSettings.SINGLETON_ID)
                .orElseGet(McpServerSettings::new);
        settings.setEnabled(enabled);
        settings.setUpdatedBy(limit(admin));
        settings.setUpdatedAt(Instant.now());
        settingsRepository.save(settings);
    }

    /** What the settings card shows for {@code owner}. */
    @Transactional(readOnly = true)
    public McpServerStatus status(String owner) {
        Instant tokenCreatedAt = owner == null ? null
                : tokenRepository.findByOwner(limit(owner)).map(McpAccessToken::getCreatedAt).orElse(null);
        return new McpServerStatus(isEnabled(), tokenCreatedAt, usageProperties.isRawPayloadsEnabled(),
                Math.max(0, usageProperties.getMaxRawPayloadLength()));
    }

    /**
     * Generates a new token for {@code owner}, replacing the previous one, and returns it. Only its
     * hash is stored: the returned value is the only time the token can be seen.
     */
    @Transactional
    public String generateToken(String owner) {
        if (owner == null || owner.isBlank()) {
            throw new IllegalArgumentException("A token needs an owner");
        }
        byte[] secret = new byte[TOKEN_BYTES];
        random.nextBytes(secret);
        String token = TOKEN_PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(secret);
        // Updated in place: deleting and inserting in one flush would hit the unique owner first.
        McpAccessToken stored = tokenRepository.findByOwner(limit(owner)).orElseGet(McpAccessToken::new);
        stored.setOwner(limit(owner));
        stored.setTokenHash(hash(token));
        stored.setCreatedAt(Instant.now());
        tokenRepository.save(stored);
        return token;
    }

    /** Revokes the token of {@code owner}, if there is one. */
    @Transactional
    public void revokeToken(String owner) {
        if (owner != null) {
            tokenRepository.deleteByOwner(limit(owner));
        }
    }

    /** The admin {@code token} belongs to, or empty when it is not a current token. */
    @Transactional(readOnly = true)
    public Optional<String> ownerOf(String token) {
        if (token == null || !token.startsWith(TOKEN_PREFIX)) {
            return Optional.empty();
        }
        return tokenRepository.findByTokenHash(hash(token)).map(McpAccessToken::getOwner);
    }

    static String hash(String token) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }

    private static String limit(String value) {
        return value == null || value.length() <= MAX_OWNER_LENGTH ? value : value.substring(0, MAX_OWNER_LENGTH);
    }
}
