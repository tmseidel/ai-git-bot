package org.remus.giteabot.agent.tools.builtin.context;

import org.remus.giteabot.util.ProcessSupport;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Runs the ripgrep binary for {@link SearchTool}.
 *
 * <p>The command line is built from a parsed {@link SearchRequest}, never from the model's raw arguments:
 * ripgrep can run programs ({@code --pre}, {@code --search-zip}, {@code --hostname-bin}) and read a config
 * file that adds such flags, and none of that may be reachable. {@code --no-config} ignores
 * {@code RIPGREP_CONFIG_PATH}; patterns go in as {@code -e} values and paths after {@code --}, so neither can
 * be read as a flag. Ignore rules come only from the workspace's git files: not from parent directories, the
 * user's global git excludes or {@code .ignore}/{@code .rgignore}. Symlinks are not followed (no {@code -L}).</p>
 */
final class Ripgrep {

    static final String BINARY = "rg";
    /** Keeps concurrent agent sessions from taking every core of the host. */
    static final int THREADS = 4;
    /** Longer lines are cut to a preview, so one minified file cannot fill the result. */
    static final int MAX_COLUMNS = 500;
    private static final int MAX_STDERR_BYTES = 8 * 1024;

    /** Reads ripgrep's stdout into the lines the tool shows. */
    @FunctionalInterface
    interface OutputParser {
        SearchTool.Lines parse(BufferedReader stdout) throws IOException;
    }

    /** One ripgrep run: the parsed stdout, and stderr for the error cases. */
    record Result(boolean finished, int exitCode, SearchTool.Lines output, String stderr) {

        /** Exit code 2 with "regex parse error": the pattern is not valid for the regex engine. */
        boolean regexError() {
            return exitCode == 2 && stderr.contains("regex parse error");
        }

        /** The short reason ripgrep gives for a regex error, e.g. {@code unclosed group}. */
        String regexErrorDescription() {
            List<String> lines = stderr.lines().map(String::strip).filter(l -> !l.isEmpty()).toList();
            for (String line : lines.reversed()) {
                if (line.startsWith("error:")) {
                    return line.substring("error:".length()).strip();
                }
            }
            return lines.isEmpty() ? "invalid regex" : lines.getLast();
        }

        /**
         * Exit code 2 with a message: ripgrep failed, e.g. on an unknown {@code -t} type. Files it could not
         * read are not reported ({@code --no-messages}) and do not count.
         */
        boolean failed() {
            return exitCode == 2 && !stderr.isBlank();
        }
    }

    private Ripgrep() {
    }

    /**
     * The whole command line for {@code request}, in this order:
     * <ol>
     *   <li>the fixed flags: no config file, ignore rules from the workspace's git files only (plus the
     *       request's {@code -u}), hidden files searched;</li>
     *   <li>the depth and the {@code -g} globs, then the exclusion of {@code .git}, last so no glob can undo it;</li>
     *   <li>{@code modeArguments}, the caller's output mode ({@code --files}, {@code --count}, ...);</li>
     *   <li>unless the request lists files: {@code -F} or the engine choice, then the request's match options,
     *       which may override the engine ({@code -P}), then each pattern as a {@code --regexp} value;</li>
     *   <li>{@code --} and then the paths, so a path that starts with {@code -} is not read as a flag.</li>
     * </ol>
     */
    static List<String> command(SearchRequest request, List<String> modeArguments, List<String> paths) {
        List<String> args = new ArrayList<>(List.of(BINARY, "--no-config", "--color", "never",
                "--no-messages", "--threads", String.valueOf(THREADS),
                "--hidden", "--no-ignore-parent", "--no-ignore-global", "--no-ignore-dot"));
        if (request.noIgnore()) {
            args.add("--no-ignore");
        }
        args.add("--max-depth");
        args.add(String.valueOf(request.maxDepth()));
        for (String glob : request.includeGlobs()) {
            args.add("--glob");
            args.add(glob);
        }
        args.add("--glob");
        args.add("!.git");
        args.addAll(modeArguments);
        if (!request.listFiles()) {
            if (request.fixedString()) {
                args.add("--fixed-strings");
            } else {
                // look-around and backreferences need PCRE2; ripgrep switches to it only for such patterns
                args.add("--engine");
                args.add("auto");
            }
            args.addAll(request.matchOptions());
            for (String pattern : request.patterns()) {
                args.add("--regexp");
                args.add(pattern);
            }
        }
        args.add("--");
        args.addAll(paths);
        return args;
    }

    /**
     * Runs ripgrep in {@code workspaceDir} with the scrubbed environment, killing it after {@code timeoutSeconds},
     * and parses its stdout. stdout goes to a file rather than a pipe: writing a long result into a pipe made
     * ripgrep more than twice as slow. The parser streams the file, so its size does not matter here; invalid
     * UTF-8 is decoded to U+FFFD.
     */
    static Result run(Path workspaceDir, List<String> command, int timeoutSeconds, OutputParser parser)
            throws IOException, InterruptedException {
        Path stdoutFile = Files.createTempFile("rg-stdout", ".txt");
        Path stderrFile = Files.createTempFile("rg-stderr", ".txt");
        try {
            ProcessBuilder pb = new ProcessBuilder(command);
            pb.directory(workspaceDir.toFile());
            pb.redirectOutput(stdoutFile.toFile());
            pb.redirectError(stderrFile.toFile());
            ProcessSupport.scrubEnvironment(pb);
            ProcessSupport.CommandResult result = ProcessSupport.run(pb, timeoutSeconds, TimeUnit.SECONDS, 0);
            if (!result.finished()) {
                return new Result(false, -1, null, "");
            }
            SearchTool.Lines output;
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(Files.newInputStream(stdoutFile),
                    StandardCharsets.UTF_8.newDecoder()
                            .onMalformedInput(CodingErrorAction.REPLACE)
                            .onUnmappableCharacter(CodingErrorAction.REPLACE)))) {
                output = parser.parse(reader);
            }
            return new Result(true, result.exitCode(), output, readHead(stderrFile));
        } finally {
            Files.deleteIfExists(stdoutFile);
            Files.deleteIfExists(stderrFile);
        }
    }

    private static String readHead(Path file) throws IOException {
        try (InputStream in = Files.newInputStream(file)) {
            return new String(in.readNBytes(MAX_STDERR_BYTES), StandardCharsets.UTF_8);
        }
    }
}
