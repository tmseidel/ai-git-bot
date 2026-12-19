package org.remus.giteabot.util;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyDescription;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

import java.lang.annotation.Annotation;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.RecordComponent;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The JSON schema of a record, for an interface that describes its input to a machine (such as the
 * arguments of an MCP tool). The record is the single definition: the schema is generated from it
 * and the input is bound to it, so the two cannot drift apart.
 *
 * <p>One property per record component:</p>
 * <ul>
 *   <li>type: {@code String}, {@code ZoneId} and {@code LocalDateTime} are strings, {@code Integer}
 *       and {@code Long} integers, {@code Boolean} booleans, an enum a string with its constants
 *       (an {@code @JsonProperty} on a constant renames it). Any other type, and primitives, are
 *       refused when the schema is built;</li>
 *   <li>{@code description} from {@link JsonPropertyDescription};</li>
 *   <li>{@code minimum}/{@code maximum} from {@link Min}/{@link Max};</li>
 *   <li>{@code required} lists the components annotated {@link NotNull};</li>
 *   <li>{@code default} is the value the canonical constructor sets when the component is absent:
 *       the record is constructed once with every component {@code null}, so a compact constructor
 *       that fills in defaults is also where the schema reads them.</li>
 * </ul>
 */
public final class RecordJsonSchema {

    private RecordJsonSchema() {
    }

    /** The properties of an object schema and the names of the required ones, in component order. */
    public record ObjectSchema(Map<String, Property> properties, List<String> required) {
    }

    /** One property of an object schema; absent values are left out of the JSON. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Property(String type,
                           @JsonProperty("enum") List<String> allowedValues,
                           Long minimum,
                           Long maximum,
                           @JsonProperty("default") Object defaultValue,
                           String description) {
    }

    /** The schema of {@code type}; fails for a component type this class does not describe. */
    public static ObjectSchema of(Class<? extends Record> type) {
        RecordComponent[] components = type.getRecordComponents();
        Record defaults = defaults(type, components);
        Map<String, Property> properties = new LinkedHashMap<>();
        List<String> required = new ArrayList<>();
        for (RecordComponent component : components) {
            Class<?> componentType = component.getType();
            Min min = annotation(type, component, Min.class);
            Max max = annotation(type, component, Max.class);
            JsonPropertyDescription description = annotation(type, component, JsonPropertyDescription.class);
            properties.put(component.getName(), new Property(
                    jsonType(type, component),
                    componentType.isEnum() ? enumValues(componentType) : null,
                    min == null ? null : min.value(),
                    max == null ? null : max.value(),
                    jsonValue(accessorValue(defaults, component)),
                    description == null ? null : description.value()));
            if (annotation(type, component, NotNull.class) != null) {
                required.add(component.getName());
            }
        }
        return new ObjectSchema(properties, List.copyOf(required));
    }

    /** The name an enum constant has in JSON: its {@code @JsonProperty} value, else its name. */
    public static String jsonName(Enum<?> constant) {
        try {
            JsonProperty property = constant.getDeclaringClass().getField(constant.name())
                    .getAnnotation(JsonProperty.class);
            return property != null && !property.value().isEmpty() ? property.value() : constant.name();
        } catch (NoSuchFieldException e) {
            throw new IllegalStateException("No field for enum constant " + constant, e);
        }
    }

    private static String jsonType(Class<?> type, RecordComponent component) {
        Class<?> componentType = component.getType();
        if (componentType == String.class || componentType == ZoneId.class || componentType == LocalDateTime.class
                || componentType.isEnum()) {
            return "string";
        }
        if (componentType == Integer.class || componentType == Long.class) {
            return "integer";
        }
        if (componentType == Boolean.class) {
            return "boolean";
        }
        throw new IllegalStateException(type.getSimpleName() + "." + component.getName() + ": no JSON schema for "
                + componentType.getName());
    }

    private static List<String> enumValues(Class<?> enumType) {
        return Arrays.stream(enumType.getEnumConstants()).map(constant -> jsonName((Enum<?>) constant)).toList();
    }

    private static Object jsonValue(Object value) {
        if (value instanceof Enum<?> constant) {
            return jsonName(constant);
        }
        if (value instanceof ZoneId || value instanceof LocalDateTime) {
            return value.toString();
        }
        return value;
    }

    private static Record defaults(Class<? extends Record> type, RecordComponent[] components) {
        Class<?>[] parameterTypes = Arrays.stream(components).map(RecordComponent::getType).toArray(Class<?>[]::new);
        try {
            return type.getDeclaredConstructor(parameterTypes).newInstance(new Object[components.length]);
        } catch (InvocationTargetException e) {
            throw new IllegalStateException(type.getSimpleName() + " cannot be constructed without arguments",
                    e.getCause());
        } catch (ReflectiveOperationException | IllegalArgumentException e) {
            throw new IllegalStateException(type.getSimpleName() + " cannot be constructed without arguments "
                    + "(primitive components are not supported)", e);
        }
    }

    private static Object accessorValue(Record record, RecordComponent component) {
        try {
            return component.getAccessor().invoke(record);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Cannot read " + component.getName(), e);
        }
    }

    /**
     * An annotation of a component wherever Java put it: on the component, its field, its accessor
     * or its type, depending on the annotation's targets.
     */
    private static <A extends Annotation> A annotation(Class<?> type, RecordComponent component, Class<A> annotation) {
        A found = component.getAnnotation(annotation);
        if (found == null) {
            found = component.getAccessor().getAnnotation(annotation);
        }
        if (found == null) {
            found = component.getAnnotatedType().getAnnotation(annotation);
        }
        if (found == null) {
            try {
                found = type.getDeclaredField(component.getName()).getAnnotation(annotation);
            } catch (NoSuchFieldException e) {
                throw new IllegalStateException("No field for record component " + component.getName(), e);
            }
        }
        return found;
    }
}
