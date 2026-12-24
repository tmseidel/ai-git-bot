package org.remus.giteabot.learning.feedback;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.remus.giteabot.admin.RepositoryPlatformFactory;
import org.remus.giteabot.admin.entity.Bot;
import org.remus.giteabot.config.BotLanguages;
import org.remus.giteabot.config.model.LocalizedText;
import org.remus.giteabot.event.model.BotIdentity;
import org.remus.giteabot.event.model.WebhookPayload;
import org.remus.giteabot.learning.CommentCommands;
import org.remus.giteabot.learning.feedback.model.FeedbackAcknowledgement;
import org.remus.giteabot.learning.feedback.model.FeedbackScope;
import org.remus.giteabot.learning.feedback.model.FeedbackSource;
import org.remus.giteabot.prworkflow.PrPayloadHydrator;
import org.remus.giteabot.prworkflow.agentreview.AgentReviewLearningSettingsResolver;
import org.remus.giteabot.prworkflow.agentreview.model.AgentReviewLearningSettings;
import org.remus.giteabot.repository.DeliveryFailures;
import org.remus.giteabot.repository.RepositoryApiClient;
import org.remus.giteabot.repository.model.PullRequestCommentKind;
import org.remus.giteabot.util.TextSupport;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Consumes {@code @bot feedback …} commands from Git comments and submitted reviews.
 *
 * <p>Every recognized command is consumed here: it either records/reads feedback or answers with a
 * short explanation. Nothing is forwarded to an AI conversation, so a malformed or unsupported
 * command can never start code review, change code, generate tests, or continue a coding session.
 * Comments that carry no feedback command return {@code false} and keep their ordinary routing.</p>
 *
 * <p>Confirmations are posted after the database write has committed and their delivery is tracked
 * per event: a failed confirmation never discards feedback, a redelivered webhook does not confirm
 * twice, and a confirmation whose delivery is uncertain is not posted again.</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class FeedbackCommandHandler {

    private final FeedbackService feedbackService;
    private final FeedbackAuthorizationService authorizationService;
    private final AgentReviewLearningSettingsResolver learningSettingsResolver;
    private final RepositoryPlatformFactory repositoryPlatformFactory;
    private final LessonsCitingFeedback lessonsCitingFeedback;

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
     * @param commentKind    which kind of provider comment carried the command, part of the dedupe
     *                       key; {@link PullRequestCommentKind#REVIEW} reads the submitted review's body
     * @param effectiveAlias the mention the provider left in the comment body, or {@code null} when it
     *                       did not rewrite it. Bitbucket replaces {@code @{account_id}} with a
     *                       readable name, so the account's own alias alone would never match
     * @return {@code true} when the comment carried feedback commands and has been consumed
     */
    public boolean tryHandle(Bot bot, WebhookPayload payload, PullRequestCommentKind commentKind,
                             String effectiveAlias) {
        Source source = sourceOf(payload, commentKind);
        if (bot == null || source == null) {
            return false;
        }
        String configured = aliasOf(bot, payload);
        String alias = effectiveAlias == null || effectiveAlias.isBlank() ? configured : effectiveAlias;
        List<FeedbackCommand> commands = FeedbackCommandParser.parse(source.body(), alias, configured);
        if (commands.isEmpty()) {
            return false;
        }
        if (payload.getRepository() == null || payload.getRepository().getOwner() == null) {
            log.debug("[Bot '{}'] Feedback command without repository context ignored", bot.getName());
            return false;
        }

        AgentReviewLearningSettings settings = learningSettingsResolver.resolve(bot);
        boolean collecting = settings.feedbackEnabled();
        // A bot that collects no feedback only consumes text that is unmistakably addressed to it: a
        // target (O1234-F2) or a subcommand (retract/list/show). Prose like "@bot feedback please, is
        // this approach OK?" keeps the routing it had before feedback commands existed.
        if (!collecting && !FeedbackCommandParser.addressesFeedback(source.body(), alias, configured)) {
            return false;
        }

        String actor = source.author();
        if (!authorizationService.canContribute(bot, actor)) {
            // A public "not permitted" answer is an invitation: with a whitelist configured, anyone
            // could make the bot comment on demand. The command is consumed, the refusal is logged.
            log.info("[Bot '{}'] Feedback command from '{}' refused: not permitted to give feedback",
                    bot.getName(), actor);
            return true;
        }
        if (!collecting) {
            log.info("[Bot '{}'] Feedback command from '{}' ignored: feedback collection is disabled",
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
        deliver(bot, payload, replies);
        return true;
    }

    /** Carries out one command; a refused or failed one does not stop the comment's other commands. */
    private Reply answer(Bot bot, FeedbackScope scope, FeedbackSource source, String actor,
                         FeedbackCommand command, String mention, AgentReviewLearningSettings settings) {
        try {
            return execute(bot, scope, source, actor, command, mention, settings);
        } catch (FeedbackRejectedException rejected) {
            return Reply.withUsage(FeedbackReplyRenderer.rejected(rejected, bot.getLanguage()));
        } catch (RuntimeException e) {
            // Details stay in the log. An exception message can carry SQL, entity names or a provider
            // error body, and this reply is published on the pull request (CWE-209).
            log.error("[Bot '{}'] Feedback command failed: {}", bot.getName(), e.getMessage(), e);
            return Reply.untracked(BotLanguages.text(bot.getLanguage(), "feedback.reply.failed"));
        }
    }

    private Reply execute(Bot bot, FeedbackScope scope, FeedbackSource source, String actor,
                          FeedbackCommand command, String mention, AgentReviewLearningSettings settings) {
        String language = bot.getLanguage();
        if (command instanceof FeedbackCommand.Help(LocalizedText message)) {
            return Reply.withUsage(FeedbackReplyRenderer.help(message, language));
        }
        return switch (command) {
            case FeedbackCommand.Submit submit -> confirmation(
                    feedbackService.submit(scope, source, submit.target(), submit.verdict(), submit.reason(), actor),
                    recorded -> FeedbackReplyRenderer.acknowledged(recorded, language));
            case FeedbackCommand.Retract retract -> confirmation(
                    feedbackService.retract(scope, retract.reference(), actor,
                            settings.isLearningMaintainer(actor)),
                    recorded -> FeedbackReplyRenderer.retracted(recorded, language));
            case FeedbackCommand.Show show -> Reply.untracked(feedbackService
                    .show(scope, show.reference())
                    .map(detail -> FeedbackReplyRenderer.show(detail, bot.getName(), mention,
                            linksOf(bot, scope),
                            lessonsCitingFeedback.lessonsCiting(scope, detail.summary().id()),
                            language))
                    .orElse(BotLanguages.text(language, "feedback.rejected.unknownFeedback",
                            show.reference())));
            case FeedbackCommand.ListRecords list -> {
                FeedbackService.ListPage page = feedbackService.list(scope, list.repositoryWide(),
                        FeedbackService.MAX_PAGE_SIZE, list.cursor());
                yield new Reply(FeedbackReplyRenderer.list(list.repositoryWide(), page, bot.getName(),
                        mention, linksOf(bot, scope), language), null, page.rows().isEmpty());
            }
            default -> throw new IllegalStateException("Unexpected value: " + command);
        };
    }

    /**
     * A new record is confirmed. A redelivery is confirmed again only when the earlier confirmation
     * was refused by the provider — and only by the one delivery that claims the retry. A pending or
     * uncertain confirmation may already be on the pull request, so it is left alone.
     */
    private Reply confirmation(FeedbackService.Recorded recorded,
                               Function<FeedbackService.Recorded, String> render) {
        if (!recorded.duplicate()) {
            return new Reply(render.apply(recorded), recorded.acknowledgementEventId(), true);
        }
        if (recorded.acknowledgement() == FeedbackAcknowledgement.FAILED
                && feedbackService.claimAcknowledgementRetry(recorded.acknowledgementEventId())) {
            return new Reply(render.apply(recorded), recorded.acknowledgementEventId(), true);
        }
        return null;
    }

    /** Posts the answers to a comment's commands as one comment. */
    private void deliver(Bot bot, WebhookPayload payload, List<Reply> replies) {
        List<Reply> posted = replies.stream()
                .filter(reply -> reply != null && !TextSupport.isBlank(reply.body()))
                .toList();
        if (posted.isEmpty()) {
            return;
        }
        String body = posted.stream().map(reply -> reply.body().strip())
                .collect(Collectors.joining("\n\n"));
        if (posted.stream().anyMatch(Reply::withUsage)) {
            body += "\n\n" + FeedbackReplyRenderer.footer(bot.getLanguage());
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
            feedbackService.markAcknowledgement(eventId, outcome);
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
            log.warn("[Bot '{}'] Cannot answer the feedback command: no pull request number",
                    bot.getName());
            return FeedbackAcknowledgement.FAILED;
        }
        try {
            RepositoryApiClient client =
                    repositoryPlatformFactory.getApiClient(bot.getGitIntegration());
            client.postPullRequestComment(owner, repo, number, body);
            return FeedbackAcknowledgement.POSTED;
        } catch (RuntimeException e) {
            FeedbackAcknowledgement outcome = DeliveryFailures.isDefiniteRefusal(e)
                    ? FeedbackAcknowledgement.FAILED : FeedbackAcknowledgement.UNCERTAIN;
            log.warn("[Bot '{}'] Feedback was handled but the reply could not be posted ({}): {}",
                    bot.getName(), outcome, e.getMessage());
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
            log.debug("[Bot '{}'] No links for feedback overviews: {}", bot.getName(), e.getMessage());
            return FeedbackLinks.NONE;
        }
    }

    /**
     * The alias of the account the bot's token authenticates as, or {@code null} when that account
     * cannot be resolved; the effective alias from the event then has to match on its own.
     */
    private String aliasOf(Bot bot, WebhookPayload payload) {
        if (bot.getGitIntegration() == null) {
            return null;
        }
        String owner = payload.ownerLogin();
        try {
            return new BotIdentity(repositoryPlatformFactory.getPlatform(bot.getGitIntegration()).getUser(owner))
                    .alias();
        } catch (IllegalStateException e) {
            log.debug("[Bot '{}'] Bot account unavailable for feedback commands: {}",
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

    private FeedbackScope scopeOf(Bot bot, WebhookPayload payload) {
        Long integrationId = bot.getGitIntegration() == null
                ? null : bot.getGitIntegration().getId();
        return new FeedbackScope(integrationId, bot.getId(),
                payload.getRepository().getOwner().getLogin(),
                payload.getRepository().getName(),
                PrPayloadHydrator.resolvePrNumber(payload));
    }

    /**
     * The identity of one command of the comment. Feedback targets are reviews on pull requests, so the
     * subject kind is always {@code PR} here; issue-thread targets are not supported.
     */
    private static FeedbackSource feedbackSourceOf(WebhookPayload payload,
                                                   PullRequestCommentKind commentKind,
                                                   Source source, FeedbackScope scope,
                                                   int position) {
        Long repositoryId = payload.getRepository().getId();
        return new FeedbackSource(scope.gitIntegrationId(), scope.botId(), scope.repoOwner(),
                scope.repoName(),
                repositoryId == null ? null : String.valueOf(repositoryId),
                FeedbackSource.SubjectKind.PR, scope.prNumber(), commentKind.name(), source.id(), position);
    }
}
