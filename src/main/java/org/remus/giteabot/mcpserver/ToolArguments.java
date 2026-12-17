package org.remus.giteabot.mcpserver;

import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * The arguments of one MCP tool call, read strictly: an unknown name or a value of the wrong type
 * is refused with a message naming the argument, so a caller never gets a silently widened result.
 */
final class ToolArguments {

    private final Map<String, Object> values;

    private ToolArguments(Map<String, Object> values) {
        this.values = values;
    }

    /** The arguments, refused when one is not among {@code allowed}. */
    static ToolArguments of(Map<String, Object> values, Set<String> allowed) {
        Map<String, Object> arguments = values == null ? Map.of() : values;
        Set<String> unknown = new TreeSet<>(arguments.keySet());
        unknown.removeAll(allowed);
        if (!unknown.isEmpty()) {
            throw new IllegalArgumentException("unknown argument(s) " + unknown + ", expected some of "
                    + new TreeSet<>(allowed));
        }
        return new ToolArguments(arguments);
    }

    String string(String name) {
        Object value = values.get(name);
        if (value == null) {
            return null;
        }
        if (value instanceof String text) {
            return text.isBlank() ? null : text.strip();
        }
        if (value instanceof Number || value instanceof Boolean) {
            return value.toString();
        }
        throw new IllegalArgumentException(name + ": expected a string");
    }

    Long number(String name) {
        Object value = values.get(name);
        if (value == null) {
            return null;
        }
        if (value instanceof Number number) {
            if (number.doubleValue() != Math.rint(number.doubleValue())) {
                throw new IllegalArgumentException(name + ": expected a whole number, got " + value);
            }
            return number.longValue();
        }
        if (value instanceof String text && !text.isBlank()) {
            try {
                return Long.parseLong(text.strip());
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException(name + ": expected a whole number, got '" + text + "'");
            }
        }
        if (value instanceof String) {
            return null;
        }
        throw new IllegalArgumentException(name + ": expected a whole number");
    }

    long requiredNumber(String name) {
        Long value = number(name);
        if (value == null) {
            throw new IllegalArgumentException(name + ": required");
        }
        return value;
    }

    /** A number between {@code min} and {@code max}; {@code fallback} when absent. */
    int bounded(String name, int fallback, int min, int max) {
        Long value = number(name);
        if (value == null) {
            return fallback;
        }
        if (value < min || value > max) {
            throw new IllegalArgumentException(name + ": must be between " + min + " and " + max + ", got " + value);
        }
        return value.intValue();
    }

    boolean flag(String name) {
        Object value = values.get(name);
        if (value == null) {
            return false;
        }
        if (value instanceof Boolean bool) {
            return bool;
        }
        if (value instanceof String text) {
            String normalized = text.strip().toLowerCase(Locale.ROOT);
            if ("true".equals(normalized) || "false".equals(normalized)) {
                return Boolean.parseBoolean(normalized);
            }
        }
        throw new IllegalArgumentException(name + ": expected true or false, got " + value);
    }
}
