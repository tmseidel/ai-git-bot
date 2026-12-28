package org.remus.giteabot.admin;

import org.remus.giteabot.admin.entity.AiIntegration;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface AiIntegrationRepository extends JpaRepository<AiIntegration, Long> {
    Optional<AiIntegration> findByName(String name);

    boolean existsByName(String name);

    /** Integrations that name {@code id} as their fallback. */
    List<AiIntegration> findByFallbackIntegrationId(Long id);
}
