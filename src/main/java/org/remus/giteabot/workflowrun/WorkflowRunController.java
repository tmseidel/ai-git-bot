package org.remus.giteabot.workflowrun;

import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.remus.giteabot.aiusage.AiUsageService;
import org.remus.giteabot.aiusage.model.AiUsageRawPayload;
import org.remus.giteabot.workflowrun.model.CancelOutcome;
import org.remus.giteabot.workflowrun.model.InteractionDetails;
import org.remus.giteabot.workflowrun.model.PrettyPayloads;
import org.remus.giteabot.workflowrun.model.RunStatus;
import org.remus.giteabot.workflowrun.model.WorkflowRunFilter;
import org.remus.giteabot.workflowrun.model.WorkflowRunFilterForm;
import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.io.IOException;
import java.time.Instant;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * The Workflow runs page: one entry per triggered workflow with its AI interactions (rounds) and
 * tool calls, filterable through the query string ({@link WorkflowRunFilterForm}), plus the
 * tool usage of the filtered runs (its own tab), the interaction details modal's content (an
 * HTML fragment), the raw payloads and their Pretty view, the export, clearing, and cancelling a single run.
 */
@Controller
@RequiredArgsConstructor
public class WorkflowRunController {

    /**
     * Where a cancel request may return to: the run list with its query string. Anything else (other
     * paths, schemes, {@code //}, CR/LF, template braces) falls back to the plain list.
     */
    private static final Pattern RETURN_TO = Pattern.compile("/workflow-runs(\\?[A-Za-z0-9._~%&=+\\-]*)?");

    private final WorkflowRunQueryService queryService;
    private final AiUsageService aiUsageService;
    private final WorkflowRunCancellationService cancellationService;
    private final MessageSource messageSource;

    /** The run list, filtered, sorted and paged by the query string ({@link WorkflowRunFilterForm}). */
    @GetMapping("/workflow-runs")
    public String list(@ModelAttribute("filter") WorkflowRunFilterForm filter, Model model) {
        WorkflowRunFilter query = filter.toFilter();
        model.addAttribute("runs", queryService.findRuns(query, filter.getPage() - 1, filter.getSize(),
                filter.isAscending()));
        addFilterModel(query, model);
        model.addAttribute("rawPayloadsEnabled", queryService.rawPayloadsEnabled());
        model.addAttribute("now", Instant.now());
        model.addAttribute("cancelRequestedRunIds", cancellationService.requestedRunIds());
        return "workflow-runs/list";
    }

    /** The tool usage of all runs matching the filters, by source and tool. */
    @GetMapping("/workflow-runs/tools")
    public String tools(@ModelAttribute("filter") WorkflowRunFilterForm filter, Model model) {
        WorkflowRunFilter query = filter.toFilter();
        // The state buttons already counted the matching runs in each state.
        Map<RunStatus, Long> stateCounts = addFilterModel(query, model);
        long matching = query.state() != null ? stateCounts.getOrDefault(query.state(), 0L)
                : stateCounts.values().stream().mapToLong(Long::longValue).sum();
        model.addAttribute("usage", queryService.toolUsage(query, matching));
        return "workflow-runs/tools";
    }

    /** One run's tools by source and tool: the content of its Tools view, rendered as an HTML fragment. */
    @GetMapping("/workflow-runs/{id}/tools")
    public String runTools(@PathVariable long id, Model model) {
        model.addAttribute("usage", queryService.toolUsageOfRun(id));
        model.addAttribute("runId", id);
        return "workflow-runs/run-tools";
    }

    /** What the filter bar shared by both tabs needs; returns the runs matching in each state. */
    private Map<RunStatus, Long> addFilterModel(WorkflowRunFilter query, Model model) {
        Map<RunStatus, Long> stateCounts = queryService.countByState(query);
        model.addAttribute("stateCounts", stateCounts);
        model.addAttribute("allCount", stateCounts.values().stream().mapToLong(Long::longValue).sum());
        model.addAttribute("options", queryService.filterOptions());
        model.addAttribute("activeNav", "workflowRuns");
        return stateCounts;
    }

    /** The details of one interaction: the content of the details modal, rendered as an HTML fragment. */
    @GetMapping("/workflow-runs/interactions/{id}")
    public String interaction(@PathVariable long id, Model model) {
        InteractionDetails details = queryService.interactionDetails(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        model.addAttribute("details", details);
        model.addAttribute("now", Instant.now());
        model.addAttribute("rawPayloadsEnabled", queryService.rawPayloadsEnabled());
        return "workflow-runs/interaction :: details";
    }

    /**
     * The raw payloads of one interaction, loaded when the raw modal opens. 404 when the
     * interaction is missing or raw payload capture is disabled.
     */
    @GetMapping(value = "/workflow-runs/interactions/{id}/raw", produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseBody
    public ResponseEntity<AiUsageRawPayload> rawPayload(@PathVariable long id) {
        return ResponseEntity.of(queryService.rawPayload(id));
    }

    /**
     * The payloads of one interaction as the Pretty view (#788): an HTML fragment loaded when the
     * payload section opens. 404 like {@link #rawPayload}.
     */
    @GetMapping("/workflow-runs/interactions/{id}/pretty")
    public String prettyPayload(@PathVariable long id, Model model) {
        PrettyPayloads pretty = queryService.prettyPayload(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        model.addAttribute("pretty", pretty);
        model.addAttribute("interactionId", id);
        return "workflow-runs/payload :: pretty";
    }

    /** The runs matching the page's filters, with interactions and tool calls, as a JSON download. */
    @GetMapping("/workflow-runs/export")
    public void export(@ModelAttribute WorkflowRunFilterForm filter, HttpServletResponse response) throws IOException {
        response.setHeader(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"workflow-runs.json\"");
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        queryService.export(filter.toFilter(), response.getOutputStream());
    }

    /**
     * Cancels one run (#764): a queued run at once, a running one at its next round boundary. A
     * repeated request, or one for a run that has ended, changes nothing.
     */
    @PostMapping("/workflow-runs/{id}/cancel")
    public String cancel(@PathVariable long id, @RequestParam(required = false) String returnTo,
                         RedirectAttributes redirectAttributes) {
        CancelOutcome outcome = cancellationService.cancel(id);
        String message = messageSource.getMessage("workflowRuns.cancel.outcome." + outcome.name(),
                new Object[]{String.valueOf(id)}, LocaleContextHolder.getLocale());
        redirectAttributes.addFlashAttribute(outcome == CancelOutcome.NOT_FOUND ? "error" : "success", message);
        return "redirect:" + safeReturnTo(returnTo);
    }

    static String safeReturnTo(String returnTo) {
        return returnTo != null && RETURN_TO.matcher(returnTo).matches() ? returnTo : "/workflow-runs";
    }

    /** Removes every finished run with its interactions and tool calls. */
    @PostMapping("/workflow-runs/clear")
    public String clear(RedirectAttributes redirectAttributes) {
        aiUsageService.clearUsage();
        redirectAttributes.addFlashAttribute("success",
                messageSource.getMessage("workflowRuns.cleared", null, LocaleContextHolder.getLocale()));
        return "redirect:/workflow-runs";
    }
}
