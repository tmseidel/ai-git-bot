package org.remus.giteabot.prworkflow.cveimpact.model;

/**
 * Whether a package is still present at a location in the head commit, as far as the bot can tell
 * without an inventory of non-vulnerable packages.
 *
 * @param state   present, absent or unknown
 * @param version the head version when known; may be {@code null}
 */
public record PackagePresence(State state, String version) {

    public enum State { PRESENT, ABSENT, UNKNOWN }

    public static PackagePresence present(String version) {
        return new PackagePresence(State.PRESENT, version);
    }

    public static PackagePresence absent() {
        return new PackagePresence(State.ABSENT, null);
    }

    public static PackagePresence unknown() {
        return new PackagePresence(State.UNKNOWN, null);
    }
}
