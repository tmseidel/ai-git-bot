package org.remus.giteabot.secret;

import lombok.extern.slf4j.Slf4j;

import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;

@Slf4j
public class SecretTemplate {
    private final SecretSourceRegistry secretSourceRegistry;
    private final List<Segment> segments;

    SecretTemplate(SecretSourceRegistry secretSourceRegistry, List<Segment> segments) {
        this.secretSourceRegistry = secretSourceRegistry;
        this.segments = segments;
    }

    public String expose() {
        return segments.stream().map(segment -> switch (segment) {
            case Segment.SecretReference(String type, String key, String raw) -> {
                Optional<SecretSource> optionalSecretSource = secretSourceRegistry.retrieve(type);

                if (optionalSecretSource.isEmpty()) {
                    log.error("Could not find secret source for {}", raw);
                    yield raw;
                }

                SecretSource secretSource = optionalSecretSource.get();
                Optional<SecretValue> resolved = secretSource.resolve(key);
                yield resolved.map(secretValue -> secretValue.value().strip()).orElse(raw);
            }
            case Segment.Literal literal -> literal.raw();
        }).collect(Collectors.joining());
    }

    /**
     * Resolves the template like {@link #expose()}, but refuses to pass an unresolved reference
     * through. Consumers that persist the result (the bootstrap configuration importer) use
     * this instead of {@code expose()}: storing the placeholder would quietly turn a missing
     * environment variable into a broken credential. For the same reason a reference whose
     * value is empty, or only whitespace, is refused: an empty variable would otherwise store a
     * blank credential, which the owning services read as "not set".
     *
     * @throws KeyResolveException when a source type is not registered, a key is not available,
     *                             a reference resolves to an empty value, or a source rejects
     *                             the key; the message never contains a resolved secret value
     */
    public String exposeOrThrow() {
        return segments.stream().map(segment -> switch (segment) {
            case Segment.SecretReference(String type, String key, String raw) -> {
                SecretSource source = secretSourceRegistry.retrieve(type)
                        .orElseThrow(() -> new KeyResolveException(
                                "No secret source is registered for " + raw));
                SecretValue value = source.resolve(key)
                        .orElseThrow(() -> new KeyResolveException("""
                                Secret reference %s \
                                could not be resolved: the key is not set, not whitelisted \
                                or does not exist""".formatted(raw)));
                String resolved = value.value().strip();
                if (resolved.isEmpty()) {
                    throw new KeyResolveException(
                            "Secret reference %s resolved to an empty value".formatted(raw));
                }
                yield resolved;
            }
            case Segment.Literal literal -> literal.raw();
        }).collect(Collectors.joining());
    }

    public String raw() {
        return segments.stream().map(Segment::raw).collect(Collectors.joining());
    }
}
