package org.remus.giteabot.prworkflow;

import org.remus.giteabot.prworkflow.model.WorkflowParamField;
import org.remus.giteabot.util.NumberSupport;

import java.util.Locale;
import java.util.Map;

/**
 * Compile-time-safe identifier for a {@link WorkflowParamField}'s
 * {@link WorkflowParamField#name() name}.
 *
 * <p>Each {@link PrWorkflow} typically declares an enum that implements
 * this interface (e.g. {@code E2eTestParam}) so the param keys used to
 * build the schema, to look values up from persisted params, and to
 * reference them from the workflow's runtime code all share a single
 * source of truth. Mistyping a name then becomes a compile error
 * instead of a silent default-value fallback at runtime.</p>
 *
 * <p>The {@link #key()} value is what hits both the persisted
 * {@code workflow_selection_params.name} column and the JSON form
 * payload, so existing rows do not need to be migrated — only the Java
 * call-sites are refactored to go through the enum.</p>
 */
public interface WorkflowParamName {

    /**
     * JSON / database key. Conventionally lower-camel-case to match the
     * existing persisted rows.
     */
    String key();

    /**
     * This parameter's value in {@code params} as an int: whole numbers in int range directly, text
     * when it parses; {@code fallback} when it is absent, not a number, fractional or out of range.
     */
    default int readInt(Map<String, Object> params, int fallback) {
        return NumberSupport.toInt(params.get(key()), fallback);
    }

    /**
     * This parameter's value in {@code params} as a constant of {@code type}, matched by name
     * ignoring case and surrounding whitespace; {@code fallback} when it is absent or names no
     * constant.
     */
    default <E extends Enum<E>> E readEnum(Map<String, Object> params, Class<E> type, E fallback) {
        Object value = params.get(key());
        if (value == null) {
            return fallback;
        }
        String name = value.toString().strip().toUpperCase(Locale.ROOT);
        for (E constant : type.getEnumConstants()) {
            if (constant.name().equals(name)) {
                return constant;
            }
        }
        return fallback;
    }
}

