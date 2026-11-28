package org.remus.giteabot.agent.tools.builtin.context;

/**
 * Field extraction from ctags' {@code --output-format=json} lines. The lines are flat
 * ({@code {"_type": "tag", "name": "foo", "kind": "class", ...}}), so a minimal scan is enough and
 * avoids a JSON parser in the static formatting code.
 */
final class CtagsJson {

    private CtagsJson() {
    }

    /** The string value of {@code fieldName}, or {@code null} when it is missing, empty or not a string. */
    static String field(String jsonLine, String fieldName) {
        // ctags JSON may or may not have a space after the colon (both formats exist
        // across versions). Find the key, skip optional whitespace, then read the value.
        String keyPattern = "\"" + fieldName + "\"";
        int keyStart = jsonLine.indexOf(keyPattern);
        if (keyStart == -1) return null;
        int pos = keyStart + keyPattern.length();
        while (pos < jsonLine.length()
                && (jsonLine.charAt(pos) == ' ' || jsonLine.charAt(pos) == ':')) {
            pos++;
        }
        if (pos >= jsonLine.length() || jsonLine.charAt(pos) != '"') return null;
        int start = pos + 1;
        // Walk forward, handling JSON string escapes
        StringBuilder value = new StringBuilder();
        for (int i = start; i < jsonLine.length(); i++) {
            char c = jsonLine.charAt(i);
            if (c == '\\' && i + 1 < jsonLine.length()) {
                value.append(jsonLine.charAt(i + 1));
                i++;
            } else if (c == '"') {
                break;
            } else {
                value.append(c);
            }
        }
        String s = value.toString();
        return s.isEmpty() ? null : s;
    }
}
