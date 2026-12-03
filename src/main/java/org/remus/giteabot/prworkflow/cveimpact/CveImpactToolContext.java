package org.remus.giteabot.prworkflow.cveimpact;

import org.remus.giteabot.prworkflow.cveimpact.model.CandidateMatch;
import org.remus.giteabot.prworkflow.cveimpact.model.ImpactVerdict;

import java.nio.file.Path;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Per-run state the {@link CveImpactToolExecutor} works on: the candidates the agent may judge, the
 * other references of the same output (over the AI limit, so off-limits), the head checkout and the
 * base-file reader for evidence checks, and the verdicts recorded so far.
 */
public final class CveImpactToolContext {

    private final Path workspace;
    private final Map<String, CandidateMatch> candidates = new LinkedHashMap<>();
    private final Set<String> otherReferences;
    private final Function<String, Optional<String>> baseFileReader;
    private final Map<String, Optional<String>> baseFiles = new HashMap<>();
    private final Map<String, ImpactVerdict> verdicts = new LinkedHashMap<>();
    private boolean completed;

    /**
     * @param workspace       read-only checkout of the pull request's head
     * @param candidates      the selected candidates
     * @param otherReferences references of the output's other entries (over the limit)
     * @param baseFileReader  content of a file at the base commit; empty when it does not exist
     */
    public CveImpactToolContext(Path workspace, List<CandidateMatch> candidates, Collection<String> otherReferences,
                                Function<String, Optional<String>> baseFileReader) {
        this.workspace = workspace;
        for (CandidateMatch match : candidates) {
            this.candidates.put(key(match.candidate().reference()), match);
        }
        this.otherReferences = otherReferences.stream().map(CveImpactToolContext::key)
                .filter(ref -> !this.candidates.containsKey(ref)).collect(Collectors.toSet());
        this.baseFileReader = baseFileReader;
    }

    public Path workspace() {
        return workspace;
    }

    public Collection<CandidateMatch> candidates() {
        return candidates.values();
    }

    public Optional<CandidateMatch> candidate(String reference) {
        return Optional.ofNullable(candidates.get(key(reference)));
    }

    /** Whether {@code reference} names an entry of this output that is not a candidate. */
    public boolean isOtherEntry(String reference) {
        return otherReferences.contains(key(reference));
    }

    /** The file at the base commit, read once per path. */
    public Optional<String> baseFile(String path) {
        return baseFiles.computeIfAbsent(path, baseFileReader);
    }

    public void record(String reference, ImpactVerdict verdict) {
        CandidateMatch match = candidates.get(key(reference));
        verdicts.put(match.candidate().reference(), verdict);
    }

    /** Verdicts by candidate reference, in recording order. */
    public Map<String, ImpactVerdict> verdicts() {
        return Map.copyOf(verdicts);
    }

    public List<CandidateMatch> unassessed() {
        return candidates.values().stream()
                .filter(m -> !verdicts.containsKey(m.candidate().reference())).toList();
    }

    public void markCompleted() {
        completed = true;
    }

    public boolean completed() {
        return completed;
    }

    private static String key(String reference) {
        return reference == null ? "" : reference.strip().toUpperCase(Locale.ROOT);
    }
}
