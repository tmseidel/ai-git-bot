package org.remus.giteabot.security;

import org.remus.giteabot.security.entity.CveImpactEntry;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface CveImpactEntryRepository extends JpaRepository<CveImpactEntry, Long> {

    List<CveImpactEntry> findByWorkflowOutputIdOrderByOrdinalAsc(Long workflowOutputId);
}
