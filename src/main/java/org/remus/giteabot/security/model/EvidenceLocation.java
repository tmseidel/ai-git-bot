package org.remus.giteabot.security.model;

/**
 * A source location an AI verdict rests on, verified by the server before it is stored.
 *
 * @param path repository-relative path
 * @param line 1-based line number
 * @param side the revision the location refers to: {@link EvidenceSide#HEAD} for the pull request,
 *             {@link EvidenceSide#BASE} for code the pull request removed
 */
public record EvidenceLocation(String path, int line, EvidenceSide side) {

    /** {@code path:line} with {@code (base)} appended for base-side locations. */
    public String label() {
        return path + ":" + line + (side == EvidenceSide.BASE ? " (base)" : "");
    }
}
