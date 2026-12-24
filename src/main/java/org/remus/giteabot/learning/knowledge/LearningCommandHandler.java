package org.remus.giteabot.learning.knowledge;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.remus.giteabot.admin.RepositoryPlatformFactory;
import org.remus.giteabot.admin.entity.Bot;
import org.remus.giteabot.config.BotLanguages;
import org.remus.giteabot.config.model.LocalizedText;
import org.remus.giteabot.event.model.BotIdentity;
import org.remus.giteabot.event.model.WebhookPayload;
import org.remus.giteabot.learning.CommentCommands;
import org.remus.giteabot.learning.feedback.FeedbackAuthorizationService;
import org.remus.giteabot.learning.feedback.FeedbackLinks;
import org.remus.giteabot.learning.feedback.model.FeedbackAcknowledgement;
import org.remus.giteabot.learning.feedback.model.FeedbackScope;
import org.remus.giteabot.learning.feedback.model.FeedbackSource;
import org.remus.giteabot.prworkflow.PrPayloadHydrator;
import org.remus.giteabot.prworkflow.agentreview.AgentReviewLearningSettingsResolver;
import org.remus.giteabot.prworkflow.agentreview.model.AgentReviewLearningSettings;
import org.remus.giteabot.repository.DeliveryFailures;
import org.remus.giteabot.repository.model.PullRequestCommentKind;
import org.remus.giteabot.util.TextSupport;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

/**
 * Consumes {@code @bot learning …} commands from Git comments and submitted reviews.
 *
 * <p>Authority comes from the bot's <em>current</em> agentic-review configuration, resolved per
 * command: only accounts on its learning-maintainer list may propose, revise, activate, reject or
 * disable lessons — an empty list grants nobody, and permission to give feedback is not authority
 * over repository policy. Reading ({@code list}, {@code show}) is open to everyone the bot accepts
 * feedback from, and keeps working with collection or learning switched off. Proposing, revising and
 * activating additionally require learning mode {@code CURATED}; disabling never does, so switching
 * learning off can never trap an active lesson.</p>
 *
 * <p>Nothing here calls a model and nothing is forwarded to an AI conversation. Confirmations follow
 * the committed write and are tracked per event like feedback confirmations: a redelivered webhook
 * neither acts twice nor confirms twice.</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class LearningCommandHandler {

    private final KnowledgeLessonService lessonService;
    private final FeedbackAuthorizationService authorizationService;
    private final AgentReviewLearningSettingsResolver learningSettingsResolver;
    private final RepositoryPlatformFactory repositoryPlatformFactory;

    /** The text, identity and author of whatever carried the command. */
    private record Source(String body, String id, String author) {
    }

    /**
     * A reply to post; {@code acknowledgementEventId} is set when its delivery is tracked, and
     * {@code withUsage} when the usage footer should follow.
     */
    private record Reply(String body, Long acknowledgementEventId, boolean withUsage) {

        static Reply untracked(String body) {
            return new Reply(body, null, false);
        }

        static Reply withUsage(String body) {
            return new Reply(body, null, true);
        }
    }

    /**
     * @param commentKind    which kind of provider comment carried the command (see
     *                       {@link org.remus.giteabot.learning.feedback.FeedbackCommandHandler})
     * @param effectiveAlias the mention the provider left in the comment body, or {@code null}
     * @return {@code true} when the comment carried lesson commands and has been consumed
     */
    public boolean tryHandle(Bot bot, WebhookPayload payload, PullRequestCommentKind commentKind,
                             String effectiveAlias) {
        Source source = sourceOf(payload, commentKind);
        if (bot == null || source == null) {
            return false;
        }
        String configured = aliasOf(bot, payload);
        String alias = effectiveAlias == null || effectiveAlias.isBlank() ? configured : effectiveAlias;
        List<LearningCommand> commands = LearningCommandParser.parse(source.body(), alias, configured);
        if (commands.isEmpty()) {
            return false;
        }
        if (payload.getRepository() == null || payload.getRepository().getOwner() == null) {
            log.debug("[Bot '{}'] Lesson command without repository context ignored", bot.getName());
            return false;
        }

        AgentReviewLearningSettings settings = learningSettingsResolver.resolve(bot);
        boolean managed = settings.curatedLearning() || !settings.learningMaintainers().isEmpty();
        // A bot without lesson management only consumes text that is unmistakably a lesson command;
        // "@bot learning from this, could you …" keeps the routing it had before.
        if (!managed && !LearningCommandParser.addressesLearning(source.body(), alias, configured)) {
            return false;
        }

        String actor = source.author();
        boolean maintainer = settings.isLearningMaintainer(actor);
        if (!maintainer && !authorizationService.canContribute(bot, actor)) {
            // Same rule as feedback: a public refusal would let anyone excluded by the whitelist
            // make the bot comment on demand. Consumed and logged.
            log.info("[Bot '{}'] Lesson command from '{}' refused: not permitted to use the bot",
                    bot.getName(), actor);
            return true;
        }

        FeedbackScope scope = scopeOf(bot, payload);
        List<Reply> replies = new ArrayList<>();
        int accepted = Math.min(commands.size(), CommentCommands.MAX_PER_COMMENT);
        for (int i = 0; i < accepted; i++) {
            FeedbackSource commandSource = feedbackSourceOf(payload, commentKind, source, scope, i + 1);
            replies.add(answer(bot, scope, commandSource, actor, commands.get(i), alias, settings));
        }
        if (commands.size() > accepted) {
            replies.add(Reply.untracked(BotLanguages.text(bot.getLanguage(),
                    "learning.reply.tooManyCommands", accepted)));
        }
        deliver(bot, payload, replies, alias);
        return true;
    }

    /** Carries out one command; a refused or failed one does not stop the comment's other commands. */
    private Reply answer(Bot bot, FeedbackScope scope, FeedbackSource source, String actor,
                         LearningCommand command, String mention, AgentReviewLearningSettings settings) {
        try {
            return execute(bot, scope, source, actor, command, mention, settings);
        } catch (LessonRejectedException rejected) {
            return Reply.withUsage(LessonReplyRenderer.rejected(rejected, bot.getLanguage()));
        } catch (RuntimeException e) {
            // Details stay in the log. An exception message can carry SQL, entity names or a provider
            // error body, and this reply is published on the pull request (CWE-209).
            log.error("[Bot '{}'] Lesson command failed: {}", bot.getName(), e.getMessage(), e);
            return Reply.untracked(BotLanguages.text(bot.getLanguage(), "lesson.reply.failed"));
        }
    }

    private Reply execute(Bot bot, FeedbackScope scope, FeedbackSource source, String actor,
                          LearningCommand command, String mention, AgentReviewLearningSettings settings) {
        String language = bot.getLanguage();
        if (command instanceof LearningCommand.Help(LocalizedText message)) {
            return Reply.withUsage(LessonReplyRenderer.help(message, language));
        }
        if (command instanceof LearningCommand.Management management) {
            LocalizedText refusal = refusal(management, settings,
                    settings.isLearningMaintainer(actor));
            if (refusal != null) {
                log.info("[Bot '{}'] Lesson command from '{}' refused: {}", bot.getName(),
                        actor, refusal.english());
                return Reply.withUsage(LessonReplyRenderer.help(refusal, language));
            }
        }
        FeedbackLinks links = linksOf(bot, scope);
        return switch (command) {
            case LearningCommand.Propose propose -> confirmation(scope,
                    lessonService.propose(scope, source, propose.feedbackReference(),
                            propose.paths(), propose.text(), actor),
                    (detail, recorded) -> LessonReplyRenderer.candidate(detail, recorded.revision(),
                            bot.getName(), mention, links, language), language);
            case LearningCommand.Revise revise -> confirmation(scope,
                    lessonService.revise(scope, source, revise.lessonReference(),
                            revise.paths(), revise.text(), actor),
                    (detail, recorded) -> LessonReplyRenderer.candidate(detail, recorded.revision(),
                            bot.getName(), mention, links, language), language);
            case LearningCommand.Activate activate -> confirmation(scope,
                    lessonService.activate(scope, source, activate.lessonReference(),
                            activate.revision(), actor),
                    (detail, recorded) -> LessonReplyRenderer.activated(detail, mention, language),
                    language);
            case LearningCommand.Reject reject -> confirmation(scope,
                    lessonService.reject(scope, source, reject.lessonReference(),
                            reject.revision(), actor),
                    (detail, recorded) -> LessonReplyRenderer.rejectedCandidate(detail,
                            recorded.revision(), mention, language), language);
            case LearningCommand.Disable disable -> confirmation(scope,
                    lessonService.disable(scope, source, disable.lessonReference(),
                            disable.reason(), actor),
                    (detail, recorded) -> LessonReplyRenderer.disabled(detail, recorded.revision(),
                            mention, language), language);
            case LearningCommand.Show show -> Reply.untracked(lessonService
                    .show(scope, show.lessonReference())
                    .map(detail -> LessonReplyRenderer.show(detail, bot.getName(), mention, links,
                            language))
                    .orElse(BotLanguages.text(language, "lesson.rejected.unknownLesson",
                            show.lessonReference())));
            case LearningCommand.ListLessons list -> {
                KnowledgeLessonService.ListPage page = lessonService.list(scope, list.state(),
                        KnowledgeLessonService.MAX_PAGE_SIZE, list.cursor());
                yield new Reply(LessonReplyRenderer.list(list.state(), page, bot.getName(),
                        scope.repoOwner() + "/" + scope.repoName(), mention, links, language),
                        null, page.rows().isEmpty());
            }
            default -> throw new IllegalStateException("Unexpected value: " + command);
        };
    }

    /** Why the actor may not run this management command right now, or {@code null}. */
    private static LocalizedText refusal(LearningCommand.Management command,
                                         AgentReviewLearningSettings settings, boolean maintainer) {
        if (!maintainer) {
            return LocalizedText.of("lesson.reply.notMaintainer");
        }
        boolean needsCuration = command instanceof LearningCommand.Propose
                || command instanceof LearningCommand.Revise
                || command instanceof LearningCommand.Activate;
        if (needsCuration && !settings.curatedLearning()) {
            return LocalizedText.of("lesson.reply.curationOff", settings.learningMode().name());
        }
        return null;
    }

    private interface Render {
        String apply(KnowledgeLessonService.Detail detail, KnowledgeLessonService.Recorded recorded);
    }

    /**
     * A new transition is confirmed. A redelivery is confirmed again only when the earlier
     * confirmation was refused by the provider — and only by the one delivery that claims the retry.
     */
    private Reply confirmation(FeedbackScope scope, KnowledgeLessonService.Recorded recorded,
                               Render render, String language) {
        if (recorded.duplicate()
                && !(recorded.acknowledgement() == FeedbackAcknowledgement.FAILED
                && lessonService.claimAcknowledgementRetry(recorded.acknowledgementEventId()))) {
            return null;
        }
        String body = lessonService.show(scope, recorded.lessonReference())
                .map(detail -> render.apply(detail, recorded))
                .orElse(BotLanguages.text(language, "lesson.reply.done",
                        recorded.revisionReference()));
        return new Reply(body, recorded.acknowledgementEventId(), false);
    }

    /** Posts the answers to a comment's commands as one comment. */
    private void deliver(Bot bot, WebhookPayload payload, List<Reply> replies, String mention) {
        List<Reply> posted = replies.stream()
                .filter(reply -> reply != null && !TextSupport.isBlank(reply.body()))
                .toList();
        if (posted.isEmpty()) {
            return;
        }
        String body = posted.stream().map(reply -> reply.body().strip())
                .collect(Collectors.joining("\n\n---\n\n"));
        if (posted.stream().anyMatch(Reply::withUsage)) {
            body += "\n\n" + LessonReplyRenderer.footer(mention, bot.getLanguage());
        }
        FeedbackAcknowledgement outcome = post(bot, payload, body);
        for (Reply reply : posted) {
            if (reply.acknowledgementEventId() != null) {
                markAcknowledgement(bot, reply.acknowledgementEventId(), outcome);
            }
        }
    }

    private void markAcknowledgement(Bot bot, Long eventId, FeedbackAcknowledgement outcome) {
        try {
            lessonService.markAcknowledgement(eventId, outcome);
        } catch (RuntimeException e) {
            log.warn("[Bot '{}'] Could not record the confirmation outcome {}: {}", bot.getName(),
                    outcome, e.getMessage());
        }
    }

    private FeedbackAcknowledgement post(Bot bot, WebhookPayload payload, String body) {
        String owner = payload.getRepository().getOwner().getLogin();
        String repo = payload.getRepository().getName();
        Long number = PrPayloadHydrator.resolvePrNumber(payload);
        if (number == null) {
            log.warn("[Bot '{}'] Cannot answer the lesson command: no pull request number",
                    bot.getName());
            return FeedbackAcknowledgement.FAILED;
        }
        try {
            repositoryPlatformFactory.getApiClient(bot.getGitIntegration())
                    .postPullRequestComment(owner, repo, number, body);
            return FeedbackAcknowledgement.POSTED;
        } catch (RuntimeException e) {
            FeedbackAcknowledgement outcome = DeliveryFailures.isDefiniteRefusal(e)
                    ? FeedbackAcknowledgement.FAILED : FeedbackAcknowledgement.UNCERTAIN;
            log.warn("[Bot '{}'] Lesson command was handled but the reply could not be posted "
                    + "({}): {}", bot.getName(), outcome, e.getMessage());
            return outcome;
        }
    }

    private FeedbackLinks linksOf(Bot bot, FeedbackScope scope) {
        if (bot.getGitIntegration() == null) {
            return FeedbackLinks.NONE;
        }
        try {
            return FeedbackLinks.of(repositoryPlatformFactory.getPlatform(bot.getGitIntegration()),
                    scope.repoOwner(), scope.repoName());
        } catch (RuntimeException e) {
            log.debug("[Bot '{}'] No links for lesson overviews: {}", bot.getName(), e.getMessage());
            return FeedbackLinks.NONE;
        }
    }

    private String aliasOf(Bot bot, WebhookPayload payload) {
        if (bot.getGitIntegration() == null) {
            return null;
        }
        try {
            return new BotIdentity(repositoryPlatformFactory.getPlatform(bot.getGitIntegration())
                    .getUser(payload.ownerLogin())).alias();
        } catch (IllegalStateException e) {
            log.debug("[Bot '{}'] Bot account unavailable for lesson commands: {}",
                    bot.getName(), e.getMessage());
            return null;
        }
    }

    private static Source sourceOf(WebhookPayload payload, PullRequestCommentKind commentKind) {
        if (payload == null || commentKind == null) {
            return null;
        }
        if (commentKind == PullRequestCommentKind.REVIEW) {
            WebhookPayload.Review review = payload.getReview();
            if (review == null) {
                return null;
            }
            return new Source(review.getContent(),
                    review.getId() == null ? null : review.getId().toString(),
                    payload.getSender() == null ? null : payload.getSender().getLogin());
        }
        WebhookPayload.Comment comment = payload.getComment();
        if (comment == null) {
            return null;
        }
        return new Source(comment.getBody(),
                comment.getId() == null ? null : comment.getId().toString(),
                comment.getUser() == null ? null : comment.getUser().getLogin());
    }

    private static FeedbackScope scopeOf(Bot bot, WebhookPayload payload) {
        Long integrationId = bot.getGitIntegration() == null ? null : bot.getGitIntegration().getId();
        return new FeedbackScope(integrationId, bot.getId(),
                payload.getRepository().getOwner().getLogin(), payload.getRepository().getName(),
                PrPayloadHydrator.resolvePrNumber(payload));
    }

    /** The identity of one command of the comment; its source key makes redelivery harmless. */
    private static FeedbackSource feedbackSourceOf(WebhookPayload payload,
                                                   PullRequestCommentKind commentKind,
                                                   Source source, FeedbackScope scope,
                                                   int position) {
        Long repositoryId = payload.getRepository().getId();
        return new FeedbackSource(scope.gitIntegrationId(), scope.botId(), scope.repoOwner(),
                scope.repoName(), repositoryId == null ? null : String.valueOf(repositoryId),
                FeedbackSource.SubjectKind.PR, scope.prNumber(), commentKind.name(), source.id(), position);
    }
}
