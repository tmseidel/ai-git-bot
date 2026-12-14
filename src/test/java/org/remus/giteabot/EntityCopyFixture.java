package org.remus.giteabot;

import org.springframework.util.ReflectionUtils;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Checks that an entity's {@code copy()} handles every field: each field is either copied or named
 * on an explicit exclusion list. A column added later without a decision for the copy then fails
 * the test instead of silently being left out of every copy.
 *
 * <p>Collection fields are not filled: an empty list would compare equal without proving anything.
 * They must be excluded and checked by the test itself.</p>
 */
public final class EntityCopyFixture {

    private EntityCopyFixture() {
    }

    /**
     * Sets every instance field of {@code entity} to a value that differs from the field's
     * default, so a copy that kept the default is told apart from one that copied the value.
     * {@code overrides} supplies values the generic choice cannot, such as a valid language code.
     */
    public static <T> T fillEveryField(T entity, Map<String, Object> overrides) {
        for (Field field : fields(entity.getClass())) {
            if (Collection.class.isAssignableFrom(field.getType()) && !overrides.containsKey(field.getName())) {
                continue;
            }
            Object value = overrides.containsKey(field.getName())
                    ? overrides.get(field.getName())
                    : distinctValue(field, ReflectionUtils.getField(field, entity));
            ReflectionUtils.setField(field, entity, value);
        }
        return entity;
    }

    /**
     * Asserts that {@code copy} carries the value of {@code source} in every field but the
     * excluded ones, and that the exclusion list names only fields that exist.
     */
    public static void assertCopiedExcept(Object source, Object copy, Set<String> excluded) {
        List<Field> fields = fields(source.getClass());
        Set<String> names = new TreeSet<>();
        fields.forEach(field -> names.add(field.getName()));
        for (String name : excluded) {
            if (!names.contains(name)) {
                fail("Excluded field " + name + " does not exist on " + source.getClass().getSimpleName());
            }
        }
        List<String> notCopied = new ArrayList<>();
        for (Field field : fields) {
            if (Collection.class.isAssignableFrom(field.getType()) && !excluded.contains(field.getName())) {
                fail("Collection field " + field.getName() + " of " + source.getClass().getSimpleName()
                        + " must be excluded here and checked element by element");
            }
            if (!excluded.contains(field.getName())
                    && !Objects.equals(ReflectionUtils.getField(field, source), ReflectionUtils.getField(field, copy))) {
                notCopied.add(field.getName());
            }
        }
        assertEquals(List.of(), notCopied, "Fields neither copied nor excluded on "
                + source.getClass().getSimpleName());
    }

    private static List<Field> fields(Class<?> type) {
        List<Field> fields = new ArrayList<>();
        for (Field field : type.getDeclaredFields()) {
            if (!Modifier.isStatic(field.getModifiers()) && !field.isSynthetic()) {
                ReflectionUtils.makeAccessible(field);
                fields.add(field);
            }
        }
        return fields;
    }

    private static Object distinctValue(Field field, Object current) {
        Class<?> type = field.getType();
        String name = field.getName();
        if (type == String.class) {
            return "value-of-" + name;
        }
        if (type == boolean.class || type == Boolean.class) {
            return !Boolean.TRUE.equals(current);
        }
        if (type == int.class || type == Integer.class) {
            return current instanceof Integer i ? i + 7 : 7;
        }
        if (type == long.class || type == Long.class) {
            return current instanceof Long l ? l + 7 : 7L;
        }
        if (type == BigDecimal.class) {
            return new BigDecimal("1.2345");
        }
        if (type == Instant.class) {
            return Instant.parse("2020-01-01T00:00:00Z");
        }
        if (type.isEnum()) {
            for (Object constant : type.getEnumConstants()) {
                if (constant != current) {
                    return constant;
                }
            }
            fail("Enum " + type.getSimpleName() + " of field " + name + " has no second constant");
        }
        try {
            // A referenced entity: a fresh instance is distinct from null and compared by identity.
            return type.getDeclaredConstructor().newInstance();
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("No test value for field " + name + " of type " + type, e);
        }
    }
}
