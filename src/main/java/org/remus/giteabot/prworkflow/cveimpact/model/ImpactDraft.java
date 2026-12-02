package org.remus.giteabot.prworkflow.cveimpact.model;

import org.remus.giteabot.security.model.ImpactClassification;
import org.remus.giteabot.security.model.ImpactDecider;
import org.remus.giteabot.security.model.VulnerabilitySeverity;

/**
 * One classified base/head pair before it is stored as a {@code cve_impact_entries} row.
 *
 * @param classification   the outcome class
 * @param decidedBy        comparison or AI
 * @param vulnerabilityId  the catalogue row
 * @param baseOccurrenceId finding in base; {@code null} when only head has it
 * @param headOccurrenceId finding in head; {@code null} when only base has it
 * @param severity         the higher reported severity of the pair (for ordering)
 * @param reasoning        short server-written explanation
 */
public record ImpactDraft(ImpactClassification classification,
                          ImpactDecider decidedBy,
                          Long vulnerabilityId,
                          Long baseOccurrenceId,
                          Long headOccurrenceId,
                          VulnerabilitySeverity severity,
                          String reasoning) {
}
