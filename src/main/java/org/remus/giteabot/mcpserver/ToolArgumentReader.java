package org.remus.giteabot.mcpserver;

import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import org.remus.giteabot.util.RecordJsonSchema;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.MapperFeature;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.exc.InvalidFormatException;
import tools.jackson.databind.exc.UnrecognizedPropertyException;

import java.lang.annotation.Annotation;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeSet;

/**
 * Binds the arguments of an MCP tool call to the tool's arguments record, strictly: an unknown
 * argument, a value of the wrong type or one outside its bounds is refused with a message naming
 * the argument, so a caller never gets a silently widened result. Enum values are read without
 * regard to case.
 */
final class ToolArgumentReader {

    private final ObjectMapper mapper;
    private final Validator validator;

    ToolArgumentReader(ObjectMapper objectMapper, Validator validator) {
        this.mapper = objectMapper.rebuild()
                .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
                .enable(MapperFeature.ACCEPT_CASE_INSENSITIVE_ENUMS)
                .build();
        this.validator = validator;
    }

    /**
     * {@code arguments} as a {@code type}, described by {@code schema} (used for the messages).
     *
     * @throws IllegalArgumentException naming the argument that was refused
     */
    <A extends Record> A read(Map<String, Object> arguments, Class<A> type, RecordJsonSchema.ObjectSchema schema) {
        A bound;
        try {
            bound = mapper.convertValue(arguments == null ? Map.of() : arguments, type);
        } catch (UnrecognizedPropertyException e) {
            throw new IllegalArgumentException("unknown argument '" + e.getPropertyName() + "', expected some of "
                    + new TreeSet<>(schema.properties().keySet()));
        } catch (JacksonException e) {
            throw new IllegalArgumentException(typeMismatch(e, schema));
        }
        List<String> violations = validator.validate(bound).stream()
                .map(ToolArgumentReader::describe)
                .sorted()
                .toList();
        if (!violations.isEmpty()) {
            throw new IllegalArgumentException(String.join("; ", violations));
        }
        return bound;
    }

    private static String typeMismatch(JacksonException e, RecordJsonSchema.ObjectSchema schema) {
        String name = e.getPath().stream()
                .map(JacksonException.Reference::getPropertyName)
                .filter(Objects::nonNull)
                .findFirst()
                .orElse(null);
        RecordJsonSchema.Property property = name == null ? null : schema.properties().get(name);
        if (property == null) {
            return "invalid arguments: " + e.getOriginalMessage();
        }
        StringBuilder message = new StringBuilder(name).append(": expected ").append(expectation(property));
        if (e instanceof InvalidFormatException invalid && invalid.getValue() != null) {
            message.append(", got '").append(invalid.getValue()).append('\'');
        }
        return message.toString();
    }

    private static String expectation(RecordJsonSchema.Property property) {
        String expected = property.allowedValues() != null ? "one of " + property.allowedValues()
                : switch (property.type()) {
                    case "integer" -> "a whole number";
                    case "boolean" -> "true or false";
                    default -> "a " + property.type();
                };
        return property.description() == null ? expected : expected + " (" + property.description() + ")";
    }

    private static String describe(ConstraintViolation<?> violation) {
        Annotation constraint = violation.getConstraintDescriptor().getAnnotation();
        String problem = switch (constraint) {
            case NotNull _ -> "required";
            case Min min -> "must be at least " + min.value() + ", got " + violation.getInvalidValue();
            case Max max -> "must be at most " + max.value() + ", got " + violation.getInvalidValue();
            default -> violation.getMessage();
        };
        return violation.getPropertyPath() + ": " + problem;
    }
}
