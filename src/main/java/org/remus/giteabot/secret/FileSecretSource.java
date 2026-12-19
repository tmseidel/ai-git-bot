package org.remus.giteabot.secret;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Resolves {@code ${file:/path/to/file}} references against the filesystem.
 * <p>
 * Only files inside the directories configured via {@code giteabot.secret.file.whitelisted-paths}
 * are readable. On top of that, a fixed set of locations is denied even when a whitelisted
 * directory contains them (see {@link #defaultDeniedPaths(Environment)}): whoever writes a
 * reference also chooses the endpoint its value is sent to, so a too-broad whitelist such as
 * {@code /} or {@code /tmp} must not hand out the process environment, the agent workspaces
 * with their checkout credentials, or the application's own configuration.
 * <p>
 * A file is checked twice: the path as written, and the path it really resolves to. Symlinks
 * are followed, because Kubernetes mounts secret volumes through them, but the real target
 * must lie inside a whitelisted directory and outside every denied one as well. Only regular
 * files of at most {@link #MAX_FILE_SIZE} bytes holding UTF-8 text are read.
 */
@Slf4j
@Component
public class FileSecretSource implements SecretSource {

    /** Upper bound for a secret file; tokens and keys are far smaller, anything bigger is a mistake. */
    static final int MAX_FILE_SIZE = 16 * 1024;

    /** The scheme of a Spring config location such as {@code classpath:} or {@code vault://}. */
    private static final Pattern URL_SCHEME = Pattern.compile("[a-z][a-z0-9+.-]*:");

    /**
     * Pseudo filesystems and well-known credential mounts that are never readable.
     * <ul>
     *     <li>{@code /proc}: {@code /proc/self/environ} would bypass the {@code ${env:...}}
     *     whitelist, {@code /proc/self/root} and {@code /proc/self/fd} escape any directory.</li>
     *     <li>{@code /sys}, {@code /dev}: device files, some of which never end.</li>
     *     <li>The Kubernetes service account token and cloud workload identity tokens, which
     *     grant access to the cluster or cloud account rather than to one service.
     *     {@code /var/run} is usually a link to {@code /run}; both spellings are listed so the
     *     check also holds where it is not.</li>
     * </ul>
     */
    private static final List<String> FIXED_DENIED_PATHS = List.of(
            "/proc",
            "/sys",
            "/dev",
            "/run/secrets/kubernetes.io",
            "/var/run/secrets/kubernetes.io",
            "/run/secrets/eks.amazonaws.com",
            "/var/run/secrets/eks.amazonaws.com",
            "/run/secrets/azure",
            "/var/run/secrets/azure");

    /** The whitelisted directories, as configured (normalized) and, where they exist, as they really resolve. */
    private final List<Path> whitelistedDirectories;

    /** The denied locations, as configured (normalized) and, where they exist, as they really resolve. */
    private final List<Path> deniedPaths;

    @Autowired
    public FileSecretSource(SecretProperties secretProperties, Environment environment) {
        this(secretProperties, defaultDeniedPaths(environment));
    }

    FileSecretSource(SecretProperties secretProperties, List<Path> deniedPaths) {
        this.deniedPaths = withRealPaths(deniedPaths.stream()
                .map(path -> path.toAbsolutePath().normalize())
                // a root working or home directory (a service without one) would deny everything
                .filter(path -> path.getParent() != null)
                .toList());

        List<String> configured = secretProperties.getFile().getWhitelistedPaths().stream()
                .filter(Objects::nonNull)
                .map(String::trim)
                .filter(entry -> !entry.isEmpty())
                .distinct()
                .toList();

        List<String> invalid = new ArrayList<>();
        List<String> denied = new ArrayList<>();
        Set<Path> directories = new LinkedHashSet<>();
        for (String entry : configured) {
            Optional<Path> directory = parseWhitelistEntry(entry);
            if (directory.isEmpty()) {
                invalid.add(entry);
                continue;
            }
            Path real = realPathIfExists(directory.get());
            if (isDenied(directory.get()) || isDenied(real)) {
                denied.add(entry);
            } else {
                directories.add(directory.get());
                directories.add(real);
            }
        }

        if (!invalid.isEmpty()) {
            throw new IllegalStateException("""
                    giteabot.secret.file.whitelisted-paths must only contain absolute directory paths \
                    without ".." segments, and not the filesystem root: %s""".formatted(invalid.stream().sorted().toList()));
        }
        if (!denied.isEmpty()) {
            throw new IllegalStateException("""
                    giteabot.secret.file.whitelisted-paths must not contain directories that are never \
                    readable, such as /proc, the agent workspaces or the application's own directories: %s. \
                    Mount the secret files somewhere else, e.g. below /run/secrets.""".formatted(denied.stream().sorted().toList()));
        }

        this.whitelistedDirectories = List.copyOf(directories);

        log.debug("File secret source configured with whitelisted directories {} and denied paths {}",
                whitelistedDirectories, this.deniedPaths);
    }

    /**
     * The locations a {@code ${file:...}} reference may never read, regardless of the whitelist:
     * the {@linkplain #FIXED_DENIED_PATHS fixed ones}, plus those of this installation.
     * <ul>
     *     <li>{@code java.io.tmpdir}, {@code giteabot.workspaces.dir} and
     *     {@code ai-git-bot.e2e.workspace-root}: agent workspaces with checked-out repositories,
     *     git credential stores and SSH private keys of the repository integrations.</li>
     *     <li>{@code user.home}: SSH keys, git, Maven, Docker and cloud CLI credentials.</li>
     *     <li>{@code user.dir}: the working directory, home of the default H2 database and of
     *     {@code config/application.properties}.</li>
     *     <li>{@code spring.config.location}, {@code spring.config.additional-location},
     *     {@code spring.config.import}: external configuration files and config trees, which may
     *     hold the database password or the encryption key.</li>
     * </ul>
     */
    static List<Path> defaultDeniedPaths(Environment environment) {
        Stream<String> installation = Stream.of("java.io.tmpdir", "user.home", "user.dir",
                        "giteabot.workspaces.dir", "ai-git-bot.e2e.workspace-root")
                .map(environment::getProperty);
        Stream<String> configLocations = Stream.of(
                        "spring.config.location", "spring.config.additional-location", "spring.config.import")
                .map(environment::getProperty)
                .filter(Objects::nonNull)
                .flatMap(value -> Arrays.stream(value.split(",")))
                .map(FileSecretSource::configLocationToPath);

        return Stream.of(FIXED_DENIED_PATHS.stream(), installation, configLocations)
                .flatMap(Function.identity())
                .filter(location -> location != null && !location.isBlank())
                .flatMap(location -> toPath(location.trim()).stream())
                .toList();
    }

    /**
     * Turns a Spring config location ({@code optional:file:/etc/bot/}, {@code configtree:/etc/config/})
     * into a path, or {@code null} for the classpath and any other non-file location.
     */
    private static String configLocationToPath(String location) {
        String trimmed = location.trim();
        if (trimmed.startsWith("optional:")) {
            trimmed = trimmed.substring("optional:".length());
        }
        if (trimmed.startsWith("file:")) {
            trimmed = trimmed.substring("file:".length());
        } else if (trimmed.startsWith("configtree:")) {
            trimmed = trimmed.substring("configtree:".length());
        } else if (URL_SCHEME.matcher(trimmed).lookingAt()) {
            return null;
        }
        // a wildcard location (config/*/) denies the directory it starts in
        int wildcard = trimmed.indexOf('*');
        return wildcard < 0 ? trimmed : trimmed.substring(0, wildcard);
    }

    private static Optional<Path> toPath(String location) {
        try {
            return Optional.of(Path.of(location));
        } catch (InvalidPathException e) {
            log.warn("Ignoring unparsable path \"{}\" while building the file secret deny list", location);
            return Optional.empty();
        }
    }

    /** A whitelist entry is valid under the same rules as a key, and must not be the filesystem root. */
    private static Optional<Path> parseWhitelistEntry(String entry) {
        try {
            Path directory = parseKey(entry);
            return directory.getParent() == null ? Optional.empty() : Optional.of(directory);
        } catch (KeyResolveException e) {
            return Optional.empty();
        }
    }

    @Override
    public Optional<SecretValue> resolve(String key) {

        if (key == null) {
            throw new KeyResolveException("Key should not be empty.");
        }

        Path requested = parseKey(key);

        if (isDenied(requested)) {
            throw new KeyResolveException("\"%s\" can not be used as a key, since files in this location are never readable.".formatted(key));
        }

        if (!isWhitelisted(requested)) {
            log.debug("File \"{}\" is not inside a directory listed in giteabot.secret.file.whitelisted-paths", key);
            return Optional.empty();
        }

        Path real;
        try {
            real = requested.toRealPath();
        } catch (NoSuchFileException e) {
            log.debug("Whitelisted file \"{}\" does not exist", key);
            return Optional.empty();
        } catch (IOException e) {
            throw new KeyResolveException("The file \"%s\" could not be read.".formatted(key), e);
        }

        if (isDenied(real) || !isWhitelisted(real)) {
            throw new KeyResolveException("""
                    The file "%s" is a link to "%s", which lies outside the whitelisted directories \
                    or in a location that is never readable.""".formatted(key, real));
        }

        // real is free of links, unless one was swapped in since toRealPath: NOFOLLOW_LINKS refuses that
        if (!Files.isRegularFile(real, LinkOption.NOFOLLOW_LINKS)) {
            throw new KeyResolveException("\"%s\" is not a regular file.".formatted(key));
        }

        return Optional.of(new SecretValue(read(key, real), type(), key));
    }

    private static Path parseKey(String key) {
        Path path;
        try {
            path = Path.of(key);
        } catch (InvalidPathException e) {
            throw new KeyResolveException("\"%s\" is not a valid file path.".formatted(key), e);
        }
        if (!path.isAbsolute()) {
            throw new KeyResolveException("The file path must be absolute. Got \"%s\" instead.".formatted(key));
        }
        if (hasParentSegment(path)) {
            throw new KeyResolveException("The file path must not contain \"..\" segments. Got \"%s\" instead.".formatted(key));
        }
        return path.normalize();
    }

    private static String read(String key, Path file) {
        byte[] bytes;
        try (InputStream in = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            // read one byte past the limit to detect an oversized file without a separate size check
            bytes = in.readNBytes(MAX_FILE_SIZE + 1);
        } catch (IOException e) {
            throw new KeyResolveException("The file \"%s\" could not be read.".formatted(key), e);
        }
        if (bytes.length > MAX_FILE_SIZE) {
            throw new KeyResolveException("The file \"%s\" is larger than %d bytes.".formatted(key, MAX_FILE_SIZE));
        }
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes))
                    .toString();
        } catch (CharacterCodingException e) {
            // no cause: the decoder's message could quote the secret's bytes
            throw new KeyResolveException("The file \"%s\" is not UTF-8 text.".formatted(key));
        }
    }

    private static boolean hasParentSegment(Path path) {
        for (Path segment : path) {
            if (segment.toString().equals("..")) {
                return true;
            }
        }
        return false;
    }

    private boolean isWhitelisted(Path path) {
        return whitelistedDirectories.stream().anyMatch(directory -> path.startsWith(directory) && !path.equals(directory));
    }

    private boolean isDenied(Path path) {
        return deniedPaths.stream().anyMatch(path::startsWith);
    }

    /** Each path as given, plus its real path where it exists and differs, so that links cannot dodge a comparison. */
    private static List<Path> withRealPaths(List<Path> paths) {
        Set<Path> result = new LinkedHashSet<>(paths);
        paths.forEach(path -> result.add(realPathIfExists(path)));
        return List.copyOf(result);
    }

    private static Path realPathIfExists(Path path) {
        try {
            return path.toRealPath();
        } catch (IOException e) {
            return path;
        }
    }

    @Override
    public String type() {
        return "file";
    }
}
