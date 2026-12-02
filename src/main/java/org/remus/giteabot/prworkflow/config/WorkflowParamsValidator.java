package org.remus.giteabot.prworkflow.config;

import org.remus.giteabot.prworkflow.config.entity.DeploymentTarget;
import org.remus.giteabot.prworkflow.config.entity.WorkflowSelection;
import org.remus.giteabot.prworkflow.deployment.model.DeploymentStrategyType;
import org.remus.giteabot.prworkflow.model.WorkflowParamField;
import org.remus.giteabot.prworkflow.model.WorkflowParamsSchema;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Validates and normalises workflow parameter maps against the
 * {@link WorkflowParamsSchema} declared by the corresponding
 * {@link org.remus.giteabot.prworkflow.PrWorkflow}.
 *
 * <p>Behaviour:</p>
 * <ul>
 *     <li>Values are kept as plain {@link String}s — they are persisted as
 *     plain strings in {@code workflow_selection_params.value} and only
 *     coerced to typed Java objects on read via {@link #typed(Map, WorkflowParamsSchema)}.</li>
 *     <li>Missing or blank values for non-required fields are filled in from
 *     {@link WorkflowParamField#defaultValue()} when present, otherwise
 *     dropped.</li>
 *     <li>Required fields must be present and non-blank; otherwise an
 *     {@link IllegalArgumentException} with a human-friendly message is
 *     thrown (errors for all fields are aggregated into a single exception).</li>
 *     <li>Type-checked values are normalised (e.g. {@code "On"} → {@code "true"},
 *     {@code "42 "} → {@code "42"}) so the persisted form is canonical.</li>
 *     <li>Integer values, including defaults, must satisfy any declared
 *     inclusive minimum/maximum bounds.</li>
 *     <li>Unknown keys (not declared in the schema) are silently dropped — the
 *     UI never submits them, but old rows after a workflow downgrade should
 *     not break.</li>
 *     <li>{@link WorkflowParamField.ParamType#DEPLOYMENT_TARGET} values must name an existing
 *     deployment target of the field's strategy type.</li>
 * </ul>
 */
@Component
public class WorkflowParamsValidator {

    /** Strategy type of the deployment target with a given name; empty when there is none. */
    private final Function<String, Optional<DeploymentStrategyType>> targetTypeLookup;

    @Autowired
    public WorkflowParamsValidator(DeploymentTargetRepository deploymentTargetRepository) {
        this(name -> deploymentTargetRepository.findByName(name).map(DeploymentTarget::getStrategyType));
    }

    /** Validator that cannot look deployment targets up and accepts any target name. */
    public WorkflowParamsValidator() {
        this((Function<String, Optional<DeploymentStrategyType>>) null);
    }

    WorkflowParamsValidator(Function<String, Optional<DeploymentStrategyType>> targetTypeLookup) {
        this.targetTypeLookup = targetTypeLookup;
    }

    /**
     * Problems with a {@link WorkflowParamField.ParamType#DEPLOYMENT_TARGET} value: an unknown
     * target, or one whose strategy type is not {@code required}.
     *
     * @param label      field label used in the messages
     * @param targetName the selected target's name
     * @param required   the strategy type the target must have; {@code null} for any
     * @param lookup     strategy type of the target with a given name
     */
    public static List<String> deploymentTargetErrors(String label, String targetName, DeploymentStrategyType required,
                                                      Function<String, Optional<DeploymentStrategyType>> lookup) {
        if (targetName == null || targetName.isBlank()) {
            return List.of("Parameter '" + label + "' is required");
        }
        Optional<DeploymentStrategyType> type = lookup.apply(targetName.strip());
        if (type.isEmpty()) {
            return List.of("Parameter '" + label + "': deployment target '" + targetName.strip()
                    + "' does not exist");
        }
        if (required != null && type.get() != required) {
            return List.of("Parameter '" + label + "': deployment target '" + targetName.strip()
                    + "' is of type " + type.get().key() + ", but " + required.key() + " is required");
        }
        return List.of();
    }

    /**
     * Validates the given raw form values against the schema and returns a
     * canonical, ordered map suitable for persistence on
     * {@link WorkflowSelection}. Empty result when the schema declares no
     * fields.
     *
     * @throws IllegalArgumentException when validation fails (aggregated message)
     */
    public Map<String, String> validate(Map<String, String> raw, WorkflowParamsSchema schema) {
        Map<String, String> normalised = new LinkedHashMap<>();
        List<String> errors = new ArrayList<>();
        for (WorkflowParamField field : schema.fields()) {
            String value = raw == null ? null : raw.get(field.name());
            if (value == null || value.isBlank()) {
                if (field.defaultValue() != null && !field.defaultValue().isBlank()) {
                    value = field.defaultValue();
                } else if (field.required()) {
                    errors.add("Parameter '" + field.label() + "' is required");
                    continue;
                } else {
                    continue;
                }
            }
            String coerced = coerce(value.trim(), field, errors);
            if (coerced != null) {
                normalised.put(field.name(), coerced);
            }
        }
        if (!errors.isEmpty()) {
            throw new IllegalArgumentException(String.join("; ", errors));
        }
        return normalised;
    }

    /**
     * Type-coerces a persisted {@code name -> String} parameter map into a
     * runtime {@code name -> typed Object} map according to the schema. Unknown
     * keys are passed through as-is so older payloads after a workflow
     * downgrade do not break consumers.
     */
    public Map<String, Object> typed(Map<String, String> raw, WorkflowParamsSchema schema) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (raw == null || raw.isEmpty()) {
            return out;
        }
        Map<String, WorkflowParamField> byName = new LinkedHashMap<>();
        if (schema != null) {
            for (WorkflowParamField f : schema.fields()) {
                byName.put(f.name(), f);
            }
        }
        for (Map.Entry<String, String> entry : raw.entrySet()) {
            WorkflowParamField field = byName.get(entry.getKey());
            String v = entry.getValue();
            if (field == null) {
                out.put(entry.getKey(), v);
                continue;
            }
            out.put(entry.getKey(), toTyped(v, field));
        }
        return out;
    }

    /**
     * Builds a display-ready parameter map for the bot Details modal by
     * iterating every field in the schema. Persisted values from {@code raw}
     * take precedence; absent fields are filled from
     * {@link WorkflowParamField#defaultValue()} so the popup always lists
     * all available parameters. SECRET fields are masked.
     */
    public Map<String, Object> describeParams(Map<String, String> raw, WorkflowParamsSchema schema) {
        Map<String, Object> display = new LinkedHashMap<>();
        if (schema == null) {
            if (raw != null) {
                display.putAll(raw);
            }
            return display;
        }
        for (WorkflowParamField field : schema.fields()) {
            String rawValue = raw != null ? raw.get(field.name()) : null;
            if (rawValue == null || rawValue.isBlank()) {
                if (field.defaultValue() != null && !field.defaultValue().isBlank()) {
                    display.put(field.name(), toTyped(field.defaultValue(), field));
                }
                continue;
            }
            if (field.type() == WorkflowParamField.ParamType.SECRET && !rawValue.isBlank()) {
                display.put(field.name(), "********");
            } else {
                display.put(field.name(), toTyped(rawValue, field));
            }
        }
        return display;
    }

    private String coerce(String text, WorkflowParamField field, List<String> errors) {
        return switch (field.type()) {
            case STRING, TEXT, SECRET -> text;
            case ENUM -> {
                List<WorkflowParamField.EnumOption> opts = field.allowedValues();
                if (!opts.isEmpty()) {
                    java.util.Optional<String> canonical = opts.stream()
                            .map(WorkflowParamField.EnumOption::key)
                            .filter(k -> k.equalsIgnoreCase(text))
                            .findFirst();
                    if (canonical.isEmpty()) {
                        errors.add("Parameter '" + field.label() + "' must be one of: "
                                + opts.stream().map(WorkflowParamField.EnumOption::key)
                                        .collect(Collectors.joining(", ")));
                    }
                    yield canonical.orElse(null);   // persist the canonical casing
                }
                yield text;
            }
            case DEPLOYMENT_TARGET -> {
                if (targetTypeLookup == null) {
                    yield text;
                }
                List<String> problems = deploymentTargetErrors(field.label(), text, field.targetStrategyType(),
                        targetTypeLookup);
                errors.addAll(problems);
                yield problems.isEmpty() ? text : null;
            }
            case BOOLEAN -> {
                if (text.equalsIgnoreCase("true") || text.equals("1") || text.equalsIgnoreCase("on")) {
                    yield "true";
                }
                if (text.equalsIgnoreCase("false") || text.equals("0") || text.equalsIgnoreCase("off")
                        || text.isEmpty()) {
                    yield "false";
                }
                errors.add("Parameter '" + field.label() + "' must be a boolean (true/false)");
                yield null;
            }
            case INTEGER -> {
                try {
                    long value = Long.parseLong(text);
                    if (field.minimum() != null && value < field.minimum()) {
                        errors.add("Parameter '" + field.label() + "' must be at least " + field.minimum());
                        yield null;
                    }
                    if (field.maximum() != null && value > field.maximum()) {
                        errors.add("Parameter '" + field.label() + "' must be at most " + field.maximum());
                        yield null;
                    }
                    yield Long.toString(value);
                } catch (NumberFormatException nfe) {
                    errors.add("Parameter '" + field.label() + "' must be an integer");
                    yield null;
                }
            }
        };
    }

    private Object toTyped(String value, WorkflowParamField field) {
        if (value == null) {
            return null;
        }
        return switch (field.type()) {
            case STRING, TEXT, SECRET, ENUM, DEPLOYMENT_TARGET -> value;
            case BOOLEAN -> value.equalsIgnoreCase("true") || value.equals("1") || value.equalsIgnoreCase("on");
            case INTEGER -> {
                try {
                    yield Long.parseLong(value.trim());
                } catch (NumberFormatException nfe) {
                    yield value;
                }
            }
        };
    }
}
