package org.remus.giteabot.workflowrun;

import jakarta.persistence.EntityManager;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.Join;
import jakarta.persistence.criteria.Path;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import lombok.RequiredArgsConstructor;
import org.remus.giteabot.aiusage.AiInteractionRepository;
import org.remus.giteabot.aiusage.AiToolCallRepository;
import org.hibernate.jpa.HibernateHints;
import org.remus.giteabot.aiusage.entity.AiInteraction;
import org.remus.giteabot.aiusage.entity.AiInteraction_;
import org.remus.giteabot.aiusage.entity.AiToolCall;
import org.remus.giteabot.aiusage.entity.AiToolCall_;
import org.remus.giteabot.aiusage.model.AiUsageRawPayload;
import org.remus.giteabot.aiusage.model.InteractionRow;
import org.remus.giteabot.aiusage.model.ToolCallRow;
import org.remus.giteabot.aiusage.model.ToolTotals;
import org.remus.giteabot.config.AiUsageProperties;
import org.remus.giteabot.workflowrun.entity.WorkflowRun;
import org.remus.giteabot.workflowrun.entity.WorkflowRun_;
import org.remus.giteabot.workflowrun.model.AttemptView;
import org.remus.giteabot.workflowrun.model.FilterOptions;
import org.remus.giteabot.workflowrun.model.InteractionDetails;
import org.remus.giteabot.workflowrun.model.PrettyPayloads;
import org.remus.giteabot.workflowrun.model.RunExport;
import org.remus.giteabot.workflowrun.model.RunStatus;
import org.remus.giteabot.workflowrun.model.RunView;
import org.remus.giteabot.workflowrun.model.ToolUsage;
import org.remus.giteabot.workflowrun.model.WorkflowRunFilter;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.SequenceWriter;

import java.io.OutputStream;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * The read side of the Workflow runs page. Only facts are stored, so every total (rounds,
 * tokens, tool calls, model and tool time, output truncated) is computed here from the
 * interactions and tool calls of the runs on the page.
 */
@Service
@RequiredArgsConstructor
public class WorkflowRunQueryService {

    /** Default page size of the run list. */
    public static final int PAGE_SIZE = 20;

    /** Upper bound for requested page sizes, the largest the rows-per-page select offers. */
    public static final int MAX_PAGE_SIZE = 100;

    /** Rows the database sends at a time while the error messages of a scope's tool calls are read. */
    private static final int ERROR_GROUP_FETCH_SIZE = 500;

    /** Runs per batch when exporting — keeps heap bounded however many runs match. */
    private static final int EXPORT_BATCH_SIZE = 50;

    private static final Sort NEWEST_FIRST = Sort.by(Sort.Direction.DESC, "startedAt")
            .and(Sort.by(Sort.Direction.DESC, "id"));

    private final WorkflowRunRepository runRepository;
    private final AiInteractionRepository interactionRepository;
    private final AiToolCallRepository toolCallRepository;
    private final AiUsageProperties usageProperties;
    private final TriggerLinks triggerLinks;
    private final ObjectMapper objectMapper;
    private final EntityManager entityManager;

    /** A page of runs matching {@code filter}, sorted by start, each with its attempts and totals. */
    @Transactional(readOnly = true)
    public Page<RunView> findRuns(WorkflowRunFilter filter, int page, int pageSize, boolean ascending) {
        Sort.Direction direction = ascending ? Sort.Direction.ASC : Sort.Direction.DESC;
        Page<WorkflowRun> runs = runRepository.findAll(WorkflowRunSpecifications.matching(filter),
                PageRequest.of(Math.max(0, page), effectivePageSize(pageSize),
                        Sort.by(direction, "startedAt").and(Sort.by(direction, "id"))));
        List<RunView> views = views(runs.getContent(), triggerLinks.urlsOf(runs.getContent()));
        return new PageImpl<>(views, runs.getPageable(), runs.getTotalElements());
    }

    /**
     * The {@code count} most recently started runs, newest first, with their attempts and totals
     * (the dashboard's card). Without a count query and without trigger links, which the card
     * does not show.
     */
    @Transactional(readOnly = true)
    public List<RunView> latestRuns(int count) {
        List<WorkflowRun> runs = runRepository.findBy(WorkflowRunSpecifications.matching(WorkflowRunFilter.none()),
                query -> query.sortBy(NEWEST_FIRST).limit(count).all());
        return views(runs, Map.of());
    }

    /** How many runs succeeded (the dashboard's GitHub star notice). */
    @Transactional(readOnly = true)
    public long countSucceededRuns() {
        return runRepository.countByState(RunStatus.SUCCEEDED);
    }

    /** The runs with their attempts (in round and attempt order) and the totals summed from them. */
    private List<RunView> views(List<WorkflowRun> runs, Map<Long, String> triggerUrls) {
        if (runs.isEmpty()) {
            return List.of();
        }
        List<Long> runIds = runs.stream().map(WorkflowRun::getId).toList();
        Map<Long, List<InteractionRow>> rowsByRun = rowsByRun(runIds);
        Map<Long, ToolTotals> toolTotals = toolCallRepository.totalsByInteraction(runIds).stream()
                .collect(Collectors.toMap(ToolTotals::interactionId, Function.identity()));
        Instant now = Instant.now();
        return runs.stream().map(run -> {
            List<InteractionRow> rows = rowsByRun.getOrDefault(run.getId(), List.of());
            List<AttemptView> attempts = new ArrayList<>(rows.size());
            for (int i = 0; i < rows.size(); i++) {
                InteractionRow row = rows.get(i);
                attempts.add(new AttemptView(row,
                        toolTotals.getOrDefault(row.id(), ToolTotals.none(row.id())),
                        i == rows.size() - 1 && run.isRoundLimitReached()));
            }
            return RunView.of(run, attempts, triggerUrls.get(run.getId()), now);
        }).toList();
    }

    /** The tool usage of one run (the run's Tools view, loaded when it is opened). */
    @Transactional(readOnly = true)
    public ToolUsage toolUsageOfRun(long runId) {
        return toolUsage((run, query, cb) -> cb.equal(run.get(WorkflowRun_.id), runId), 1);
    }

    /**
     * The tool usage of all runs matching {@code filter} together.
     *
     * @param runs how many runs match {@code filter}, which the caller has already counted
     */
    @Transactional(readOnly = true)
    public ToolUsage toolUsage(WorkflowRunFilter filter, long runs) {
        if (runs == 0) {
            return ToolUsage.none(0);
        }
        return toolUsage(WorkflowRunSpecifications.matching(filter), runs);
    }

    /**
     * The tool calls of the runs matching {@code scope}, aggregated by the database: however many
     * calls the scope holds, only one row per tool, per slowest round and per distinct error
     * message is read, and of the error messages only those that are listed are kept.
     */
    private ToolUsage toolUsage(Specification<WorkflowRun> scope, long runs) {
        List<ToolUsage.CallGroup> groups = callGroups(scope);
        if (groups.isEmpty()) {
            return ToolUsage.none(runs);
        }
        try (Stream<ToolUsage.ErrorGroup> errors = errorGroups(scope)) {
            return ToolUsage.of(groups, slowestCalls(scope, groups), errors, runs);
        }
    }

    /** Calls, failures, durations and runs per source and tool. */
    private List<ToolUsage.CallGroup> callGroups(Specification<WorkflowRun> scope) {
        CriteriaBuilder cb = entityManager.getCriteriaBuilder();
        CriteriaQuery<ToolUsage.CallGroup> query = cb.createQuery(ToolUsage.CallGroup.class);
        ToolCallScope calls = ToolCallScope.of(query, scope, cb);
        Path<Long> duration = calls.call().get(AiToolCall_.durationMs);
        Expression<Long> failed = cb.sum(cb.<Long>selectCase()
                .when(cb.isFalse(calls.call().get(AiToolCall_.success)), 1L).otherwise(0L));
        query.select(cb.construct(ToolUsage.CallGroup.class, calls.source(), calls.toolName(),
                        cb.count(calls.call()), failed, cb.sum(duration), cb.min(duration), cb.max(duration),
                        cb.countDistinct(calls.run().get(WorkflowRun_.id))))
                .where(calls.where())
                .groupBy(calls.source(), calls.toolName());
        return entityManager.createQuery(query).getResultList();
    }

    /**
     * The round of each tool's slowest call, the earliest one on a tie: the calls that took as long
     * as their tool's maximum in {@code groups}, one condition per tool.
     */
    private List<ToolUsage.SlowestCall> slowestCalls(Specification<WorkflowRun> scope,
                                                     List<ToolUsage.CallGroup> groups) {
        CriteriaBuilder cb = entityManager.getCriteriaBuilder();
        CriteriaQuery<ToolUsage.SlowestCall> query = cb.createQuery(ToolUsage.SlowestCall.class);
        ToolCallScope calls = ToolCallScope.of(query, scope, cb);
        Predicate atMaximum = cb.or(groups.stream().map(group -> cb.and(
                cb.equal(calls.source(), group.source()),
                cb.equal(calls.toolName(), group.toolName()),
                cb.equal(calls.call().get(AiToolCall_.durationMs), group.maxMs()))).toArray(Predicate[]::new));
        query.select(cb.construct(ToolUsage.SlowestCall.class, calls.source(), calls.toolName(),
                        cb.min(calls.interaction().get(AiInteraction_.id))))
                .where(calls.where(), atMaximum)
                .groupBy(calls.source(), calls.toolName());
        return entityManager.createQuery(query).getResultList();
    }

    /**
     * The failed calls per source, tool and error message, each tool's most frequent message first
     * (the most recent first among equally frequent ones), as {@link ToolUsage#of} expects them.
     * Read as a stream with a fetch size: across all runs there can be many distinct messages.
     */
    private Stream<ToolUsage.ErrorGroup> errorGroups(Specification<WorkflowRun> scope) {
        CriteriaBuilder cb = entityManager.getCriteriaBuilder();
        CriteriaQuery<ToolUsage.ErrorGroup> query = cb.createQuery(ToolUsage.ErrorGroup.class);
        ToolCallScope calls = ToolCallScope.of(query, scope, cb);
        Path<String> message = calls.call().get(AiToolCall_.errorMessage);
        Expression<Long> count = cb.count(calls.call());
        Expression<Long> latest = cb.max(calls.interaction().get(AiInteraction_.id));
        query.select(cb.construct(ToolUsage.ErrorGroup.class, calls.source(), calls.toolName(), message,
                        count, latest))
                .where(calls.where(), cb.isFalse(calls.call().get(AiToolCall_.success)))
                .groupBy(calls.source(), calls.toolName(), message)
                .orderBy(cb.asc(calls.source()), cb.asc(calls.toolName()), cb.desc(count), cb.desc(latest));
        return entityManager.createQuery(query)
                .setHint(HibernateHints.HINT_FETCH_SIZE, ERROR_GROUP_FETCH_SIZE)
                .getResultStream();
    }

    /**
     * The tool calls of the runs matching a scope, as roots of {@code query}. The run is a second
     * root rather than a join, so the scope applies to it as it does to the run list, subqueries
     * included.
     */
    private record ToolCallScope(Root<AiToolCall> call, Join<AiToolCall, AiInteraction> interaction,
                                 Root<WorkflowRun> run, Predicate where) {

        static ToolCallScope of(CriteriaQuery<?> query, Specification<WorkflowRun> scope, CriteriaBuilder cb) {
            Root<AiToolCall> call = query.from(AiToolCall.class);
            Join<AiToolCall, AiInteraction> interaction = call.join(AiToolCall_.interaction);
            Root<WorkflowRun> run = query.from(WorkflowRun.class);
            return new ToolCallScope(call, interaction, run, cb.and(cb.equal(interaction.get(AiInteraction_.workflowRun), run),
                    scope.toPredicate(run, query, cb)));
        }

        Path<String> source() {
            return call.get(AiToolCall_.source);
        }

        Path<String> toolName() {
            return call.get(AiToolCall_.toolName);
        }
    }

    /** How many runs match {@code filter} in each state, ignoring the filter's own state. */
    @Transactional(readOnly = true)
    public Map<RunStatus, Long> countByState(WorkflowRunFilter filter) {
        Map<RunStatus, Long> counts = new EnumMap<>(RunStatus.class);
        for (RunStatus state : RunStatus.values()) {
            counts.put(state, runRepository.count(WorkflowRunSpecifications.matching(filter.withState(state))));
        }
        return counts;
    }

    /** The values the dropdown filters offer: only those that have runs. */
    @Transactional(readOnly = true)
    public FilterOptions filterOptions() {
        return new FilterOptions(runRepository.findProjects(), runRepository.findWorkflowTypes(),
                runRepository.findBots());
    }

    /** Everything the details modal shows about one interaction, or empty when it does not exist. */
    @Transactional(readOnly = true)
    public Optional<InteractionDetails> interactionDetails(long id) {
        Optional<InteractionRow> found = interactionRepository.findRowById(id);
        if (found.isEmpty()) {
            return Optional.empty();
        }
        InteractionRow row = found.get();
        WorkflowRun run = runRepository.findById(row.runId()).orElseThrow();
        return Optional.of(new InteractionDetails(row, interactionRepository.findStackTraceById(id), run,
                interactionRepository.countRoundsOfRun(run.getId()), triggerLinks.urlsOf(List.of(run)).get(run.getId()),
                toolCallRepository.findByInteraction_IdOrderBySequence(id)));
    }

    /**
     * The raw payloads of one interaction, or empty when it does not exist or raw payload capture
     * is disabled (stored payloads are then not shown either).
     */
    @Transactional(readOnly = true)
    public Optional<AiUsageRawPayload> rawPayload(long id) {
        return rawPayloadsEnabled() ? interactionRepository.findRawPayloadById(id) : Optional.empty();
    }

    /**
     * The payloads of one interaction read for the Pretty view (#788), or empty when the
     * interaction does not exist or raw payload capture is disabled (as {@link #rawPayload}).
     */
    @Transactional(readOnly = true)
    public Optional<PrettyPayloads> prettyPayload(long id) {
        return rawPayload(id).map(raw -> PayloadPrettifier.prettify(raw, maxRawPayloadLength()));
    }

    public boolean rawPayloadsEnabled() {
        return usageProperties.isRawPayloadsEnabled();
    }

    /**
     * The length at which raw payloads are cut when they are captured ({@code ai-usage.max-raw-payload-length}),
     * or 0 when they are stored in full.
     */
    public int maxRawPayloadLength() {
        return Math.max(0, usageProperties.getMaxRawPayloadLength());
    }

    /** One interaction without its raw payloads, or empty when it does not exist. */
    @Transactional(readOnly = true)
    public Optional<InteractionRow> interaction(long id) {
        return interactionRepository.findRowById(id);
    }

    /** The tool calls of one run without their arguments, in interaction and sequence order. */
    @Transactional(readOnly = true)
    public List<ToolCallRow> toolCallRowsOfRun(long runId) {
        return toolCallRepository.findRowsByRunId(runId);
    }

    /**
     * A page of the tool calls of one run with their arguments, in interaction and sequence order.
     *
     * @param page     0-based page
     * @param pageSize rows per page, at most {@value #MAX_PAGE_SIZE}; the default when not positive
     */
    @Transactional(readOnly = true)
    public Page<AiToolCall> toolCallsOfRun(long runId, int page, int pageSize) {
        return toolCallRepository.findPageByRunId(runId, PageRequest.of(Math.max(0, page), effectivePageSize(pageSize)));
    }

    /**
     * Streams the runs matching {@code filter} as a JSON array of {@link RunExport}s, newest first.
     * Runs are read in batches of {@value #EXPORT_BATCH_SIZE}, each continuing after the last run
     * written (by start, then id) rather than at an offset, so runs started or cleared during the
     * export neither repeat nor push others out. The persistence context is cleared after each
     * batch, so heap use stays bounded however many runs match.
     */
    public void export(WorkflowRunFilter filter, OutputStream outputStream) {
        export(filter, outputStream, EXPORT_BATCH_SIZE);
    }

    void export(WorkflowRunFilter filter, OutputStream outputStream, int batchSize) {
        Specification<WorkflowRun> matching = WorkflowRunSpecifications.matching(filter);
        try (SequenceWriter writer = objectMapper.writer().writeValuesAsArray(outputStream)) {
            WorkflowRun last = null;
            List<WorkflowRun> batch;
            do {
                Specification<WorkflowRun> next = last == null
                        ? matching : matching.and(WorkflowRunSpecifications.startedBefore(last));
                batch = runRepository.findBy(next, query -> query.sortBy(NEWEST_FIRST).limit(batchSize).all());
                if (!batch.isEmpty()) {
                    List<Long> runIds = batch.stream().map(WorkflowRun::getId).toList();
                    Map<Long, List<InteractionRow>> rowsByRun = rowsByRun(runIds);
                    Map<Long, List<AiToolCall>> callsByInteraction = toolCallRepository.findByRunIds(runIds).stream()
                            .collect(Collectors.groupingBy(call -> call.getInteraction().getId()));
                    for (WorkflowRun run : batch) {
                        writer.write(new RunExport(run, rowsByRun.getOrDefault(run.getId(), List.of()).stream()
                                .map(row -> new RunExport.Interaction(row,
                                        callsByInteraction.getOrDefault(row.id(), List.of())))
                                .toList()));
                    }
                    last = batch.getLast();
                }
                writer.flush();
                entityManager.clear();
            } while (batch.size() == batchSize);
        }
    }

    /** The interactions of the given runs (without raw payloads), by run, in round and attempt order. */
    private Map<Long, List<InteractionRow>> rowsByRun(Collection<Long> runIds) {
        return interactionRepository.findRowsByRunIds(runIds).stream()
                .collect(Collectors.groupingBy(InteractionRow::runId, LinkedHashMap::new, Collectors.toList()));
    }

    private static int effectivePageSize(int pageSize) {
        return pageSize > 0 ? Math.min(pageSize, MAX_PAGE_SIZE) : PAGE_SIZE;
    }
}
