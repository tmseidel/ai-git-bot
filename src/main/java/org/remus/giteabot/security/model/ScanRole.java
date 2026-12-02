package org.remus.giteabot.security.model;

import java.util.Locale;
import java.util.Optional;

/** Which commit of a pull request a scan report covers. */
public enum ScanRole {
    /** The commit of the target branch the pull request is compared against. */
    BASE,
    /** The pull request's head commit. */
    HEAD;

    /** The role named {@code value} ({@code base} / {@code head}, any case); empty otherwise. */
    public static Optional<ScanRole> parse(String value) {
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
