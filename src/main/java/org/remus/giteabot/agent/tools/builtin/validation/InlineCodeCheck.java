package org.remus.giteabot.agent.tools.builtin.validation;

import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Recognises interpreter calls that run code from the command line ({@code python3 -c},
 * {@code ruby -e}). Their exit code says nothing about the project, so they are no validation (#784).
 * Files and modules ({@code -m pytest}) stay allowed.
 */
final class InlineCodeCheck {

    /**
     * An interpreter's options, matched at the start of one argument. Options without a value can be
     * combined in front of each, as in {@code -Bc}.
     *
     * @param inlineCode   the option that runs inline code
     * @param valueFollows options whose value is the next argument
     * @param lastOption   options after which everything belongs to the program
     */
    private record Interpreter(Pattern inlineCode, Pattern valueFollows, Pattern lastOption) {
    }

    /** A dash and any options without a value. */
    private static final String PYTHON_FLAGS = "-[bBdEhiIOPqRsSuvVx]*";
    private static final String RUBY_FLAGS = "-[acdhlnpsSUvwy]*";

    private static final Interpreter PYTHON = new Interpreter(
            Pattern.compile(PYTHON_FLAGS + "c"),
            Pattern.compile(PYTHON_FLAGS + "[WX]$"),
            Pattern.compile("[^-]|-$|" + PYTHON_FLAGS + "m"));
    private static final Interpreter RUBY = new Interpreter(
            Pattern.compile(RUBY_FLAGS + "e"),
            Pattern.compile(RUBY_FLAGS + "[CEIr]$"),
            Pattern.compile("[^-]|--?$"));

    private static final Map<String, Interpreter> INTERPRETERS =
            Map.of("python3", PYTHON, "python", PYTHON, "ruby", RUBY);

    private InlineCodeCheck() {
    }

    static boolean runsInlineCode(String tool, List<String> arguments) {
        Interpreter interpreter = INTERPRETERS.get(tool);
        if (interpreter == null || arguments == null) {
            return false;
        }
        for (int i = 0; i < arguments.size(); i++) {
            String argument = arguments.get(i);
            if (interpreter.inlineCode().matcher(argument).lookingAt()) {
                return true;
            }
            if (interpreter.lastOption().matcher(argument).lookingAt()) {
                return false;
            }
            if (interpreter.valueFollows().matcher(argument).lookingAt()) {
                i++;
            }
        }
        return false;
    }
}
