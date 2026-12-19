package org.remus.giteabot.mcpserver;

import org.remus.giteabot.mcpserver.entity.McpServerSettings;
import org.springframework.data.jpa.repository.JpaRepository;

public interface McpServerSettingsRepository extends JpaRepository<McpServerSettings, Long> {
}
