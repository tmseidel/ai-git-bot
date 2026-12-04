package org.remus.giteabot.prworkflow;

import java.util.Map;

/** Access to the argument maps the PR-workflow agents pass to their tool executors. */
public final class WorkflowToolArguments {

    private WorkflowToolArguments() {
    }

    /**
     * The string form of {@code args[key]}.
     *
     * @throws IllegalArgumentException if the argument is missing or empty
     */
    public static String requireString(Map<String, Object> args, String key) {
        Object raw = args.get(key);
        if (raw == null) {
            throw new IllegalArgumentException("Missing required argument '" + key + "'");
        }
        String value = raw.toString();
        if (value.isEmpty()) {
            throw new IllegalArgumentException("Required argument '" + key + "' must not be empty");
        }
        return value;
    }
}
