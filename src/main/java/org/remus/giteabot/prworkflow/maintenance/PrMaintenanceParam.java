package org.remus.giteabot.prworkflow.maintenance;

import org.remus.giteabot.prworkflow.WorkflowParamName;

/**
 * Compile-time-safe identifiers for the {@link PrMaintenanceWorkflow} parameter keys, mirroring
 * {@code I18nCoverageParam}. The {@link #key()} value is the persisted
 * {@code workflow_selection_params.name}; no migration is needed to add one.
 */
public enum PrMaintenanceParam implements WorkflowParamName {

    /**
     * Upper bound on the conflicted files the agent resolves; above it the run hands the pull
     * request over to a human without calling the AI.
     */
    MAX_CONFLICTED_FILES("maxConflictedFiles");

    private final String key;

    PrMaintenanceParam(String key) {
        this.key = key;
    }

    @Override
    public String key() {
        return key;
    }
}
