package org.remus.giteabot.security.model;

import java.util.Locale;
import java.util.Optional;

/** The revision an {@link EvidenceLocation} refers to. */
public enum EvidenceSide {
    /** The pull request's target: a line the pull request removed. */
    BASE,
    /** The pull request's head commit. */
    HEAD;

    /** The side named {@code value} ({@code base} / {@code head}, any case); empty otherwise. */
    public static Optional<EvidenceSide> parse(String value) {
        if (value == null) {
            return Optional.empty();
        }
        return switch (value.strip().toLowerCase(Locale.ROOT)) {
            case "base" -> Optional.of(BASE);
            case "head" -> Optional.of(HEAD);
            default -> Optional.empty();
        };
    }
}
