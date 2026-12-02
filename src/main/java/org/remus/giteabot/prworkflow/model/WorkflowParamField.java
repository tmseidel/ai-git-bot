package org.remus.giteabot.prworkflow.model;

import org.remus.giteabot.prworkflow.PrWorkflow;
import org.remus.giteabot.prworkflow.WorkflowParamName;
import org.remus.giteabot.prworkflow.deployment.model.DeploymentStrategyType;

import java.util.List;
import java.util.Objects;

/**
 * One typed parameter exposed by a {@link PrWorkflow} via
 * {@link PrWorkflow#paramsSchema()}. Used by the workflow-configuration UI
 * to render dynamic form fields and by
 * {@link org.remus.giteabot.prworkflow.config.WorkflowParamsValidator} to
 * validate persisted JSON before a run.
 *
 * <p>This is a deliberately small subset of JSON Schema: it covers the
 * primitive types operators actually need today (strings, booleans, integers,
 * long-form text, secrets that should be masked in the UI, and enumerated
 * choices rendered as radio-button groups) without dragging in a full schema
 * engine for the per-workflow settings.</p>
 *
 * @param name          JSON key under which the value is stored
 *                      (lower-camel-case)
 * @param label         human-readable label shown in the admin UI
 * @param type          primitive type used for HTML input rendering and
 *                      validation
 * @param required      when {@code true}, the field must be present and
 *                      non-blank
 * @param defaultValue  default applied when the params JSON omits the key
 *                      (may be {@code null})
 * @param description   short hint shown beneath the input
 * @param allowedValues ordered list of permitted choices; non-empty only when
 *                      {@code type == }{@link ParamType#ENUM}
 * @param minimum       inclusive lower bound for {@link ParamType#INTEGER};
 *                      {@code null} means no lower bound
 * @param maximum       inclusive upper bound for {@link ParamType#INTEGER};
 *                      {@code null} means no upper bound
 * @param targetStrategyType for {@link ParamType#DEPLOYMENT_TARGET}: the strategy type a selected
 *                      target must have; {@code null} accepts targets of any type
 */
public record WorkflowParamField(
        String name,
        String label,
        ParamType type,
        boolean required,
        String defaultValue,
        String description,
        List<EnumOption> allowedValues,
        Long minimum,
        Long maximum,
        DeploymentStrategyType targetStrategyType) {

    public WorkflowParamField {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(label, "label");
        Objects.requireNonNull(type, "type");
        if (name.isBlank()) {
            throw new IllegalArgumentException("name must not be blank");
        }
        allowedValues = allowedValues == null ? List.of() : List.copyOf(allowedValues);
        if (type == ParamType.ENUM && allowedValues.isEmpty()) {
            throw new IllegalArgumentException(
                    "ENUM field '" + name + "' must define at least one allowedValues option");
        }
        if (type != ParamType.ENUM && !allowedValues.isEmpty()) {
            throw new IllegalArgumentException(
                    "allowedValues is only supported for ENUM fields, but field '" + name
                            + "' has type " + type);
        }
        if (type != ParamType.INTEGER && (minimum != null || maximum != null)) {
            throw new IllegalArgumentException(
                    "minimum/maximum is only supported for INTEGER fields, but field '" + name
                            + "' has type " + type);
        }
        if (type != ParamType.DEPLOYMENT_TARGET && targetStrategyType != null) {
            throw new IllegalArgumentException(
                    "targetStrategyType is only supported for DEPLOYMENT_TARGET fields, but field '" + name
                            + "' has type " + type);
        }
        if (minimum != null && maximum != null && minimum > maximum) {
            throw new IllegalArgumentException("minimum must not exceed maximum (field '" + name + "')");
        }
        for (EnumOption opt : allowedValues) {
            Objects.requireNonNull(opt, "allowedValues entry must not be null (field '" + name + "')");
            if (opt.key() == null || opt.key().isBlank()) {
                throw new IllegalArgumentException(
                        "allowedValues option key must not be blank (field '" + name + "')");
            }
            if (opt.label() == null || opt.label().isBlank()) {
                throw new IllegalArgumentException(
                        "allowedValues option label must not be blank (field '" + name
                                + "', key '" + opt.key() + "')");
            }
        }
    }

    /**
     * Constructor for fields that are not {@link ParamType#DEPLOYMENT_TARGET deployment targets}.
     */
    public WorkflowParamField(String name,
                              String label,
                              ParamType type,
                              boolean required,
                              String defaultValue,
                              String description,
                              List<EnumOption> allowedValues,
                              Long minimum,
                              Long maximum) {
        this(name, label, type, required, defaultValue, description, allowedValues, minimum, maximum, null);
    }

    /**
     * A {@link ParamType#DEPLOYMENT_TARGET} field: the value is the name of a deployment target,
     * rendered as a dropdown of the targets of {@code strategyType}.
     *
     * @param strategyType the strategy type a selected target must have; {@code null} for any
     */
    public static WorkflowParamField deploymentTarget(WorkflowParamName name,
                                                      String label,
                                                      boolean required,
                                                      String description,
                                                      DeploymentStrategyType strategyType) {
        return new WorkflowParamField(Objects.requireNonNull(name, "name").key(), label,
                ParamType.DEPLOYMENT_TARGET, required, null, description, List.of(), null, null, strategyType);
    }

    /**
     * Backwards-compatible constructor for fields without numeric bounds.
     */
    public WorkflowParamField(String name,
                              String label,
                              ParamType type,
                              boolean required,
                              String defaultValue,
                              String description,
                              List<EnumOption> allowedValues) {
        this(name, label, type, required, defaultValue, description, allowedValues, null, null);
    }

    /**
     * Convenience constructor for non-{@link ParamType#ENUM ENUM} fields that
     * takes a {@link WorkflowParamName} enum value for compile-time key safety.
     */
    public WorkflowParamField(WorkflowParamName name,
                              String label,
                              ParamType type,
                              boolean required,
                              String defaultValue,
                              String description) {
        this(Objects.requireNonNull(name, "name").key(),
                label, type, required, defaultValue, description, List.of());
    }

    /**
     * Convenience constructor for bounded {@link ParamType#INTEGER INTEGER}
     * fields with a compile-time-safe parameter name.
     */
    public WorkflowParamField(WorkflowParamName name,
                              String label,
                              ParamType type,
                              boolean required,
                              String defaultValue,
                              String description,
                              Long minimum,
                              Long maximum) {
        this(Objects.requireNonNull(name, "name").key(),
                label, type, required, defaultValue, description, List.of(), minimum, maximum);
    }

    /**
     * Convenience constructor for {@link ParamType#ENUM ENUM} fields.
     * Automatically sets {@code type = ENUM}.
     */
    public WorkflowParamField(WorkflowParamName name,
                              String label,
                              boolean required,
                              String defaultValue,
                              String description,
                              List<EnumOption> allowedValues) {
        this(Objects.requireNonNull(name, "name").key(),
                label, ParamType.ENUM, required, defaultValue, description, allowedValues);
    }

    /**
     * One selectable option for a field of type {@link ParamType#ENUM}.
     *
     * @param key         persisted string value (e.g. {@code "ephemeral"})
     * @param label       short human-readable label shown next to the radio button
     * @param description optional longer explanation shown as helper text
     */
    public record EnumOption(String key, String label, String description) {

    }

    public enum ParamType {
        /** Single-line text. */
        STRING,
        /** Multi-line text (rendered as a textarea). */
        TEXT,
        /** Checkbox; persisted as {@code true} / {@code false}. */
        BOOLEAN,
        /** Whole number; persisted as a JSON number. */
        INTEGER,
        /** Like {@link #STRING} but masked in the Bot Details modal. */
        SECRET,
        /** Enumerated choice rendered as a radio-button group in the UI. */
        ENUM,
        /**
         * Name of a deployment target, rendered as a dropdown of the targets of the field's
         * {@link WorkflowParamField#targetStrategyType() strategy type}.
         */
        DEPLOYMENT_TARGET
    }
}

