package org.remus.giteabot.prworkflow.cveimpact.model;

import java.util.Locale;

/** The {@code formalDecision} parameter of the cve-impact workflow. */
public enum FormalDecisionMode {

    /** Only a comment; the workflow never requests changes or approves. */
    NONE("none"),

    /**
     * Request changes when a finding at or above {@code decisionMinSeverity} is affected by the
     * change; approve only to lift such a request of an earlier run.
     */
    REQUEST_CHANGES_ON_AFFECTED("request-changes-on-affected");

    private final String key;

    FormalDecisionMode(String key) {
        this.key = key;
    }

    public String key() {
        return key;
    }

    /** The mode of a parameter value; anything unknown is {@link #NONE}. */
    public static FormalDecisionMode fromKey(Object value) {
        String text = value == null ? "" : value.toString().strip().toLowerCase(Locale.ROOT).replace('_', '-');
        for (FormalDecisionMode mode : values()) {
            if (mode.key.equals(text)) {
                return mode;
            }
        }
        return NONE;
    }
}
