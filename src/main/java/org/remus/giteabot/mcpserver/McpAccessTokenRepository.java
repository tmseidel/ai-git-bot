package org.remus.giteabot.mcpserver;

import org.remus.giteabot.mcpserver.entity.McpAccessToken;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface McpAccessTokenRepository extends JpaRepository<McpAccessToken, Long> {

    Optional<McpAccessToken> findByOwner(String owner);

    Optional<McpAccessToken> findByTokenHash(String tokenHash);

    void deleteByOwner(String owner);
}
