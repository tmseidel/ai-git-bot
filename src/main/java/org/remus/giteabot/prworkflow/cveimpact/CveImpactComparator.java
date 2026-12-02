package org.remus.giteabot.prworkflow.cveimpact;

import org.remus.giteabot.prworkflow.cveimpact.model.ImpactDraft;
import org.remus.giteabot.prworkflow.cveimpact.model.OccurrenceView;
import org.remus.giteabot.prworkflow.cveimpact.model.PackagePresence;
import org.remus.giteabot.security.model.ImpactClassification;
import org.remus.giteabot.security.model.ImpactDecider;
import org.remus.giteabot.security.model.VulnerabilitySeverity;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.function.BiFunction;

/**
 * Deterministic base/head comparison of two scans — a pure function of the stored findings.
 *
 * <p>Findings are matched by the comparison key {@code (vulnerability, package without version,
 * manifest path)}, where the vulnerability matches across its aliases (a CVE in base equals the
 * GHSA naming it in head). Within one key, equal versions pair first.</p>
 * <ul>
 *     <li>head only → {@link ImpactClassification#INTRODUCED_BY_DEPENDENCY};</li>
 *     <li>both, other version → {@link ImpactClassification#STILL_AFFECTED};</li>
 *     <li>both, same version → {@link ImpactClassification#UNCHANGED} (the AI reachability step
 *     of a later release revisits these);</li>
 *     <li>base only → {@link ImpactClassification#FIXED_BY_UPGRADE} when the package is still at
 *     that location in head, {@link ImpactClassification#FIXED_BY_REMOVAL} when it is gone. Scans
 *     only list vulnerable packages, so presence comes from other head findings of the package or
 *     from the {@code presence} lookup (e.g. the manifest file at the head commit).</li>
 * </ul>
 */
public final class CveImpactComparator {

    private static final Comparator<ImpactDraft> ORDER = Comparator
            .comparing(ImpactDraft::classification)
            .thenComparing(d -> -d.severity().rank())
            .thenComparing(d -> d.vulnerabilityId() == null ? Long.MAX_VALUE : d.vulnerabilityId());

    private CveImpactComparator() {
    }

    /**
     * Compares base and head findings.
     *
     * @param presence package presence in head for a base-only finding whose package no other head
     *                 finding mentions: {@code (occurrence, headFindingsAtLocation)} → presence
     * @return drafts ordered by class, then severity (highest first)
     */
    public static List<ImpactDraft> compare(List<OccurrenceView> base, List<OccurrenceView> head,
                                            BiFunction<OccurrenceView, List<OccurrenceView>, PackagePresence> presence) {
        List<OccurrenceView> unmatchedBase = new ArrayList<>(base);
        List<OccurrenceView> unmatchedHead = new ArrayList<>(head);
        List<ImpactDraft> drafts = new ArrayList<>();

        // Pass 1: same vulnerability, same location, same version.
        for (OccurrenceView b : List.copyOf(unmatchedBase)) {
            OccurrenceView match = unmatchedHead.stream()
                    .filter(h -> h.sameLocation(b) && h.sameVulnerability(b)
                            && Objects.equals(h.installedVersion(), b.installedVersion()))
                    .findFirst().orElse(null);
            if (match != null) {
                unmatchedBase.remove(b);
                unmatchedHead.remove(match);
                drafts.add(draft(ImpactClassification.UNCHANGED, b, match,
                        "Same version " + version(b.installedVersion()) + " in base and head."));
            }
        }
        // Pass 2: same vulnerability, same location, other version.
        for (OccurrenceView b : List.copyOf(unmatchedBase)) {
            OccurrenceView match = unmatchedHead.stream()
                    .filter(h -> h.sameLocation(b) && h.sameVulnerability(b))
                    .findFirst().orElse(null);
            if (match != null) {
                unmatchedBase.remove(b);
                unmatchedHead.remove(match);
                drafts.add(draft(ImpactClassification.STILL_AFFECTED, b, match,
                        "Version changed from " + version(b.installedVersion()) + " to "
                                + version(match.installedVersion()) + ", which is still affected."));
            }
        }
        // Base only: fixed — by upgrade when the package is still there, else by removal.
        for (OccurrenceView b : unmatchedBase) {
            List<OccurrenceView> headAtLocation = head.stream().filter(h -> h.sameLocation(b)).toList();
            PackagePresence state = headAtLocation.isEmpty()
                    ? presence.apply(b, headAtLocation)
                    : PackagePresence.present(headAtLocation.getFirst().installedVersion());
            if (state == null) {
                state = PackagePresence.unknown();
            }
            switch (state.state()) {
                case ABSENT -> drafts.add(draft(ImpactClassification.FIXED_BY_REMOVAL, b, null,
                        "The package is no longer at " + b.manifestPath() + " in head."));
                case PRESENT -> drafts.add(draft(ImpactClassification.FIXED_BY_UPGRADE, b, null,
                        state.version() == null
                                ? "The package is still at " + b.manifestPath() + ", in a version that is not affected."
                                : "Version changed from " + version(b.installedVersion()) + " to "
                                        + state.version() + ", which is not affected."));
                case UNKNOWN -> drafts.add(draft(ImpactClassification.FIXED_BY_UPGRADE, b, null,
                        "Not reported for head; whether the package is still at " + b.manifestPath()
                                + " could not be determined."));
            }
        }
        // Head only: introduced.
        for (OccurrenceView h : unmatchedHead) {
            boolean versionChange = base.stream().anyMatch(b -> b.sameLocation(h));
            drafts.add(draft(ImpactClassification.INTRODUCED_BY_DEPENDENCY, null, h,
                    versionChange
                            ? "The package's version at " + h.manifestPath() + " changed into the affected range."
                            : "New vulnerable package at " + h.manifestPath() + "."));
        }
        drafts.sort(ORDER);
        return drafts;
    }

    private static ImpactDraft draft(ImpactClassification classification, OccurrenceView base, OccurrenceView head,
                                     String reasoning) {
        OccurrenceView any = base != null ? base : head;
        VulnerabilitySeverity severity = VulnerabilitySeverity.max(
                base == null ? null : base.severity(), head == null ? null : head.severity());
        return new ImpactDraft(classification, ImpactDecider.COMPARISON, any.vulnerabilityId(),
                base == null ? null : base.occurrenceId(), head == null ? null : head.occurrenceId(),
                severity, reasoning);
    }

    private static String version(String version) {
        return version == null || version.isBlank() ? "(unknown)" : version;
    }
}
