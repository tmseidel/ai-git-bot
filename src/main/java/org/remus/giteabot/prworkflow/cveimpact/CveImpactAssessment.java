package org.remus.giteabot.prworkflow.cveimpact;

import lombok.extern.slf4j.Slf4j;
import org.remus.giteabot.admin.AiIntegrationConcurrencyLimiter;
import org.remus.giteabot.admin.entity.Bot;
import org.remus.giteabot.agent.validation.Workspace;
import org.remus.giteabot.agent.validation.WorkspaceService;
import org.remus.giteabot.agent.validation.model.PullRequestWorkspaceMode;
import org.remus.giteabot.agent.validation.model.WorkspaceResult;
import org.remus.giteabot.ai.AiClient;
import org.remus.giteabot.prworkflow.WorkflowCancelledException;
import org.remus.giteabot.prworkflow.WorkflowToolSurface;
import org.remus.giteabot.prworkflow.WorkflowToolSurfaceFactory;
import org.remus.giteabot.prworkflow.cveimpact.model.CandidateMatch;
import org.remus.giteabot.prworkflow.cveimpact.model.CandidateSelection;
import org.remus.giteabot.prworkflow.cveimpact.model.ImpactVerdict;
import org.remus.giteabot.prworkflow.model.PrWorkflowContext;
import org.remus.giteabot.repository.RepositoryApiClient;
import org.remus.giteabot.repository.RepositoryPlatform;
import org.remus.giteabot.security.model.ImpactDecider;
import org.springframework.web.client.HttpClientErrorException;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * The AI step of the {@code cve-impact} workflow (#619, release 2), run on every pull request: the
 * {@link CveImpactAgent} judges the selected candidates — findings of the head scan whose ecosystem
 * the pull request changes — on a read-only head checkout, holding the bot's AI concurrency slot only
 * for that call. The verdicts replace the candidates' pending state. Candidates without a verdict —
 * budget exhausted, AI failure, no checkout — stay {@code NEEDS_HUMAN}; the run itself never fails
 * because of this step.
 *
 * <p>Not a Spring singleton — created per bot by {@link CveImpactServiceFactory}.</p>
 */
@Slf4j
public class CveImpactAssessment {

    private final RepositoryPlatform platform;
    private final RepositoryApiClient client;
    private final Supplier<AiClient> aiClient;
    private final Bot bot;
    private final CveImpactRecorder recorder;
    private final WorkspaceService workspaceService;
    private final WorkflowToolSurfaceFactory surfaceFactory;
    private final CveImpactAgent agent;
    private final AiIntegrationConcurrencyLimiter concurrencyLimiter;

    public CveImpactAssessment(RepositoryPlatform platform,
                               Supplier<AiClient> aiClient,
                               Bot bot,
                               CveImpactRecorder recorder,
                               WorkspaceService workspaceService,
                               WorkflowToolSurfaceFactory surfaceFactory,
                               CveImpactAgent agent,
                               AiIntegrationConcurrencyLimiter concurrencyLimiter) {
        this.platform = platform;
        this.client = platform.getClient();
        this.aiClient = aiClient;
        this.bot = bot;
        this.recorder = recorder;
        this.workspaceService = workspaceService;
        this.surfaceFactory = surfaceFactory;
        this.agent = agent;
        this.concurrencyLimiter = concurrencyLimiter;
    }

    /**
     * What to assess.
     *
     * @param selection the stored candidates (with references); those over the limit are already
     *                  stored as not analysed
     */
    public record Request(PrWorkflowContext context, String owner, String repo, long prNumber, String headRef,
                          String baseSha, String prTitle, String diff, Long outputId, CandidateSelection selection,
                          int maxToolRounds) {
    }

    /**
     * @param candidates  candidates selected for the agent
     * @param assessed    candidates the agent gave a verdict
     * @param overLimit   candidates beyond {@code maxAiFindings}
     * @param aiRequested whether the agent ran (an AI request was made)
     */
    public record Outcome(int candidates, int assessed, int overLimit, boolean aiRequested) {

        String describe() {
            if (candidates == 0 && overLimit == 0) {
                return "no candidates: the pull request changes no source or manifest file of an affected ecosystem";
            }
            return candidates + " candidate(s), " + assessed + " assessed by the AI"
                    + (overLimit == 0 ? "" : ", " + overLimit + " over the limit");
        }
    }

    public Outcome assess(Request request) {
        List<CandidateMatch> selected = request.selection().selected();
        int overLimit = request.selection().overLimit().size();
        if (selected.isEmpty()) {
            return new Outcome(0, 0, overLimit, false);
        }
        AssessResult result = runAgent(request, selected);
        recorder.applyVerdicts(request.outputId(), result.verdicts());
        return new Outcome(selected.size(), result.assessed(), overLimit, result.aiRequested());
    }

    private record AssessResult(Map<String, ImpactVerdict> verdicts, int assessed, boolean aiRequested) {
    }

    private AssessResult runAgent(Request request, List<CandidateMatch> selected) {
        AiClient ai = resolveAiClient();
        if (ai == null) {
            return notAssessed(selected, "Not analysed: the bot has no usable AI integration.", false);
        }
        PrWorkflowContext context = request.context();
        context.requireActive("before preparing the cve-impact checkout");
        WorkspaceResult ws = workspaceService.preparePullRequestWorkspace(platform, request.owner(), request.repo(),
                request.headRef(), request.prNumber(), PullRequestWorkspaceMode.READ_ONLY);
        if (!ws.success()) {
            log.warn("cve-impact: checkout of PR #{} failed: {}", request.prNumber(), ws.error());
            return notAssessed(selected, "Not analysed: the pull request could not be checked out.", false);
        }
        try (Workspace workspace = ws.workspace()) {
            CveImpactToolContext toolContext = new CveImpactToolContext(workspace.path(), selected,
                    recorder.entryReferences(request.outputId()),
                    path -> baseFile(request.owner(), request.repo(), path, request.baseSha()));
            WorkflowToolSurface surface = surfaceFactory.create(bot, client, CveImpactAgent.WORKFLOW_TOOLS,
                    request.owner(), request.repo(), request.prNumber(), workspace);
            String kickoff = CveImpactPromptLibrary.kickoff(request.prNumber(), request.prTitle(), selected,
                    request.diff());
            context.requireActive("before running the cve-impact agent");
            context.appendStep("cve-impact-assessment", "Assessing " + selected.size()
                    + " candidate(s) with the AI");
            CveImpactAgent.Result result;
            try {
                result = concurrencyLimiter.withPermit(bot.getAiIntegration(),
                        () -> agent.assess(ai, surface, toolContext, kickoff, request.maxToolRounds()));
            } catch (WorkflowCancelledException e) {
                throw e;
            } catch (RuntimeException e) {
                log.warn("cve-impact: agent failed for PR #{}: {}", request.prNumber(), e.getMessage());
                return collect(toolContext, "Not assessed: the AI request failed.");
            }
            return collect(toolContext, result.budgetExhausted()
                    ? "Not assessed: the AI ran out of tool rounds." : "Not assessed by the AI.");
        }
    }

    /** The agent's verdicts, plus {@code NEEDS_HUMAN} for every candidate it left open. */
    private static AssessResult collect(CveImpactToolContext toolContext, String openReason) {
        Map<String, ImpactVerdict> verdicts = new LinkedHashMap<>(toolContext.verdicts());
        int assessed = (int) verdicts.values().stream().filter(v -> v.decidedBy() == ImpactDecider.AI).count();
        for (CandidateMatch open : toolContext.unassessed()) {
            verdicts.put(open.candidate().reference(), ImpactVerdict.notAssessed(openReason));
        }
        return new AssessResult(verdicts, assessed, true);
    }

    private AiClient resolveAiClient() {
        try {
            return aiClient.get();
        } catch (RuntimeException e) {
            log.warn("cve-impact: no AI client for bot {}: {}", bot.getId(), e.getMessage());
            return null;
        }
    }

    private static AssessResult notAssessed(List<CandidateMatch> selected, String reason, boolean aiRequested) {
        Map<String, ImpactVerdict> verdicts = new LinkedHashMap<>();
        for (CandidateMatch match : selected) {
            verdicts.put(match.candidate().reference(), ImpactVerdict.notAssessed(reason));
        }
        return new AssessResult(verdicts, 0, aiRequested);
    }

    private Optional<String> baseFile(String owner, String repo, String path, String baseSha) {
        try {
            return Optional.ofNullable(client.getFileContent(owner, repo, path, baseSha));
        } catch (HttpClientErrorException.NotFound e) {
            return Optional.empty();
        } catch (RuntimeException e) {
            log.debug("cve-impact: could not read {} at {}: {}", path, baseSha, e.getMessage());
            return Optional.empty();
        }
    }
}
