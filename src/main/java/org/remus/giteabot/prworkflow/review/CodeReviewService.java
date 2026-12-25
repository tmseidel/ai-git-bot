package org.remus.giteabot.prworkflow.review;

import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.NonNull;
import org.remus.giteabot.ai.AiClient;
import org.remus.giteabot.ai.model.AiMessage;
import org.remus.giteabot.ai.model.ChatTurn;
import org.remus.giteabot.ai.model.StopReason;
import org.remus.giteabot.config.BotLanguages;
import org.remus.giteabot.config.ReviewConfigProperties;
import org.remus.giteabot.event.model.BotIdentity;
import org.remus.giteabot.event.model.WebhookPayload;
import org.remus.giteabot.notification.CommentAcknowledgement;
import org.remus.giteabot.prworkflow.review.enrichment.PrContextEnricher;
import org.remus.giteabot.repository.RepositoryApiClient;
import org.remus.giteabot.repository.model.CommentId;
import org.remus.giteabot.repository.model.PostReviewAction;
import org.remus.giteabot.repository.model.RepositoryUser;
import org.remus.giteabot.repository.model.Review;
import org.remus.giteabot.repository.model.ReviewComment;
import org.remus.giteabot.session.SessionService;
import org.remus.giteabot.session.entity.ReviewSession;
import org.remus.giteabot.util.BotMention;
import org.remus.giteabot.util.GlobSet;
import org.remus.giteabot.util.Globs;
import org.springframework.web.client.HttpClientErrorException;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

/**
 * Core code-review business logic.  Not a Spring-managed singleton — instances
 * are created per-bot by {@link org.remus.giteabot.admin.BotWebhookService}
 * with the bot's own {@link AiClient} and {@link RepositoryApiClient}.
 */
@Slf4j
public class CodeReviewService {

    static final int MAX_DIFF_CHARS_FOR_CONTEXT = 60000;

    private final RepositoryApiClient repositoryClient;
    private final AiClient aiClient;
    private final SessionService sessionService;
    /** The account the bot's Git integration authenticates as, by repository owner. */
    private final Function<String, RepositoryUser> botAccount;
    private final String sessionPromptKey;
    private final String reviewSystemPrompt;
    private final PrContextEnricher contextEnricher;
    private final int maxDiffCharsPerChunk;
    private final int maxDiffChunks;
    private final int retryTruncatedChunkChars;
    private final GlobSet excludedFiles;
    /** The bot's response language (#688): the fixed texts of posted comments; {@code null} = English. */
    private final String language;
    /** Optional advisory task-suggestion client; {@code null} disables the MR task section. */
    private final TaskSuggestionClient taskSuggestionClient;

    public CodeReviewService(RepositoryApiClient repositoryClient, AiClient aiClient,
                             SessionService sessionService, Function<String, RepositoryUser> botAccount,
                             ReviewConfigProperties reviewConfig,
                             String sessionPromptKey, String reviewSystemPrompt,
                             int maxDiffCharsPerChunk, int maxDiffChunks, int retryTruncatedChunkChars,
                             String excludedFilePatterns, String language) {
        this(repositoryClient, aiClient, sessionService, botAccount, reviewConfig, sessionPromptKey,
                reviewSystemPrompt, maxDiffCharsPerChunk, maxDiffChunks, retryTruncatedChunkChars,
                excludedFilePatterns, language, null);
    }

    public CodeReviewService(RepositoryApiClient repositoryClient, AiClient aiClient,
                             SessionService sessionService, Function<String, RepositoryUser> botAccount,
                             ReviewConfigProperties reviewConfig,
                             String sessionPromptKey, String reviewSystemPrompt,
                             int maxDiffCharsPerChunk, int maxDiffChunks, int retryTruncatedChunkChars,
                             String excludedFilePatterns, String language,
                             TaskSuggestionClient taskSuggestionClient) {
        if (sessionPromptKey == null || sessionPromptKey.isBlank()) {
            throw new IllegalArgumentException("Session prompt key is required");
        }
        if (reviewSystemPrompt == null || reviewSystemPrompt.isBlank()) {
            throw new IllegalArgumentException("Review system prompt is required");
        }
        this.repositoryClient = repositoryClient;
        this.aiClient = aiClient;
        this.sessionService = sessionService;
        this.botAccount = botAccount;
        this.sessionPromptKey = sessionPromptKey;
        this.reviewSystemPrompt = reviewSystemPrompt;
        this.contextEnricher = new PrContextEnricher(repositoryClient, reviewConfig);
        this.maxDiffCharsPerChunk = maxDiffCharsPerChunk;
        this.maxDiffChunks = maxDiffChunks;
        this.retryTruncatedChunkChars = retryTruncatedChunkChars;
        this.excludedFiles = GlobSet.ofValid(Globs.splitList(excludedFilePatterns),
                problem -> log.warn("Ignoring excluded file pattern. {}", problem));
        this.language = language;
        this.taskSuggestionClient = taskSuggestionClient;
    }

    /** A fixed text of a posted comment in the bot's response language. */
    private String text(String key, Object... args) {
        return BotLanguages.text(language, key, args);
    }

    private String emptyReview() {
        return "⚠️ *" + text("review.classic.emptyReview") + "*";
    }

    private String emptyResponse() {
        return "⚠️ *" + text("review.classic.emptyResponse") + "*";
    }

    /**
     * Fetches the PR diff and strips any file sections matching the configured
     * exclude patterns before it reaches chunking, enrichment, or the AI.
     */
    private String fetchFilteredDiff(String owner, String repo, Long prNumber) {
        String diff = repositoryClient.getPullRequestDiff(owner, repo, prNumber);
        return DiffFileFilter.filter(diff, excludedFiles);
    }

                                                                                                                                            /**
     * Reviews the pull request's diff and posts the review, submitted with {@code action} as the
     * bot's review state.
     *
     * @return {@code true} when a review was posted, {@code false} when there was no diff to review
     * @throws RuntimeException when the review failed, e.g. because every AI call failed
     */
    public boolean reviewPullRequest(WebhookPayload payload, String promptName, PostReviewAction action) {
        String owner = payload.getRepository().getOwner().getLogin();
        String repo = payload.getRepository().getName();
        Long prNumber = payload.getPullRequest().getNumber();
        String prTitle = payload.getPullRequest().getTitle();
        String prBody = payload.getPullRequest().getBody();

        log.info("Starting code review for PR #{} '{}' in {}/{}, prompt={}", prNumber, prTitle, owner, repo, promptName);

        try {
            String diff = fetchFilteredDiff(owner, repo, prNumber);
            if (diff == null || diff.isBlank()) {
                log.warn("No diff found for PR #{} in {}/{}", prNumber, owner, repo);
                return false;
            }

            String systemPrompt = reviewSystemPrompt;

            // Build enriched context for better review quality
            String headRef = resolveHeadRef(payload);
            String additionalContext = gatherAdditionalContext(owner, repo, prNumber, diff, headRef, prBody);

            ReviewSession session = sessionService.getOrCreateSession(owner, repo, prNumber, sessionPromptKey);

            String review;
            String taskSuggestions = "";
            if (session.getMessages().isEmpty()) {
                // Initial review: use the chunked diff review with enriched context
                log.debug("LLM request [reviewDiff] for PR #{}: systemPrompt length={}, prTitle='{}', prBody length={}, diff length={}, additionalContext length={}",
                        prNumber, systemPrompt != null ? systemPrompt.length() : 0, prTitle,
                        prBody != null ? prBody.length() : 0, diff.length(),
                        additionalContext != null ? additionalContext.length() : 0);
                review = reviewDiffWithChunking(prTitle, prBody, diff, systemPrompt, additionalContext);
                log.debug("LLM response [reviewDiff] for PR #{}: length={}, preview='{}'",
                        prNumber, review.length(),
                        review.substring(0, Math.min(review.length(), 500)));

                if (review == null || review.isBlank()) {
                    review = emptyReview();
                }

                // Advisory only and only on the first automated review of the MR: later push
                // reviews and conversational replies never repeat or refresh the suggestions.
                taskSuggestions = taskSuggestionsSection(owner, repo, prNumber);

                // Store a summary user message and the review in the session
                String userSummary = buildPrSummaryMessage(prTitle, prBody);
                sessionService.addMessage(session, "user", userSummary);
                sessionService.addMessage(session, "assistant", review);
            } else {
                // PR was updated: use conversation history with the current diff and enriched context
                String updateMessage = buildPrUpdateMessage(prTitle, diff);
                List<AiMessage> history = sessionService.toAiMessages(session);
                // Fresh enrichment is request-only context; keep file snapshots out of stored history.
                String modelInput = additionalContext.isBlank()
                        ? updateMessage
                        : updateMessage + "\n\n**Additional Context:**\n" + additionalContext;

                log.debug("LLM request [chat/update] for PR #{}: history size={}, modelInput length={}, systemPrompt length={}",
                        prNumber, history.size(), modelInput.length(),
                        systemPrompt != null ? systemPrompt.length() : 0);
                review = ask(history, modelInput, systemPrompt, emptyReview());
                log.debug("LLM response [chat/update] for PR #{}: length={}, preview='{}'",
                        prNumber, review.length(), review.substring(0, Math.min(review.length(), 500)));

                sessionService.addMessage(session, "user", updateMessage);
                sessionService.addMessage(session, "assistant", review);
            }



            String commentBody = formatReviewComment(review, taskSuggestions);
            repositoryClient.postReview(owner, repo, prNumber, commentBody, action);

            // Compact context window to reduce memory/token usage for subsequent calls
            sessionService.compactContextWindow(session);

            log.info("Code review completed for PR #{} in {}/{}", prNumber, owner, repo);
            return true;
        } catch (Exception e) {
            log.error("Code review failed for PR #{} in {}/{}: {}", prNumber, owner, repo, e.getMessage());
            throw e;
        }
    }

    public void handleBotCommand(WebhookPayload payload, String promptName) {
        String owner = payload.getRepository().getOwner().getLogin();
        String repo = payload.getRepository().getName();
        Long prNumber = payload.getIssue().getNumber();
        CommentId commentId = payload.getComment().getId();
        String commentBody = payload.getComment().getBody();

        log.info("Handling bot command in comment #{} for PR #{} in {}/{}", commentId, prNumber, owner, repo);

        try {
            CommentAcknowledgement.acknowledge(repositoryClient, owner, repo, commentId);

            String systemPrompt = reviewSystemPrompt;

            // Get or create session
            ReviewSession session = sessionService.getOrCreateSession(owner, repo, prNumber, sessionPromptKey);
            boolean newSession = session.getMessages().isEmpty();
            String diff = fetchFilteredDiff(owner, repo, prNumber);
            if (diff == null) {
                log.warn("Failed to fetch diff for PR #{} in {}/{}", prNumber, owner, repo);
                return;
            }

            // If session is empty, add context from the PR
            if (newSession) {
                var prContext = buildPrContextString(payload, diff, owner, repo, prNumber);
                sessionService.addMessage(session, "user", prContext);
                sessionService.addMessage(session, "assistant",
                        "I've reviewed the pull request context. How can I help you?");
            }

            // Send the comment as a new message in the conversation
            List<AiMessage> history = sessionService.toAiMessages(session);
            String messageForAi = newSession
                    ? commentBody
                    : buildBotCommandFollowUpMessage(commentBody, diff);
            log.debug("LLM request [chat/botCommand] for PR #{}: history size={}, commentBody length={}, systemPrompt length={}",
                    prNumber, history.size(), commentBody.length(),
                    systemPrompt != null ? systemPrompt.length() : 0);
            log.debug("LLM request [chat/botCommand] user message: '{}'",
                    commentBody.substring(0, Math.min(commentBody.length(), 500)));
            String response = ask(history, messageForAi, systemPrompt, emptyResponse());
            log.debug("LLM response [chat/botCommand] for PR #{}: length={}, preview='{}'",
                    prNumber, response.length(), response.substring(0, Math.min(response.length(), 500)));

            // Store messages in session
            sessionService.addMessage(session, "user", commentBody);
            sessionService.addMessage(session, "assistant", response);

            // Post the response as a comment on the PR
            String formattedResponse = formatBotResponse(response);
            repositoryClient.postPullRequestComment(owner, repo, prNumber, formattedResponse);

            // Compact context window to reduce memory/token usage
            sessionService.compactContextWindow(session);

            log.info("Bot command handled for comment #{} on PR #{} in {}/{}", commentId, prNumber, owner, repo);
        } catch (Exception e) {
            log.error("Failed to handle bot command for comment #{} on PR #{} in {}/{}: {}",
                    commentId, prNumber, owner, repo, e.getMessage());
            if (e instanceof RuntimeException runtimeException) {
                throw runtimeException;
            }
            throw new IllegalStateException(
                    "Failed to handle bot command for comment #" + commentId
                            + " on PR #" + prNumber,
                    e);
        }
    }

    private @NonNull String buildPrContextString(WebhookPayload payload, String diff,
                                                    String owner, String repo, Long prNumber) {
        String prContext = "This is a pull request. " +
                "Title: " + payload.getIssue().getTitle() + "\n" +
                "Description: " + (payload.getIssue().getBody() != null ? payload.getIssue().getBody() : "N/A");
        if (diff != null && !diff.isBlank()) {
            // Truncate diff to avoid excessively large context
            String truncatedDiff = diff.length() > MAX_DIFF_CHARS_FOR_CONTEXT
                    ? diff.substring(0, MAX_DIFF_CHARS_FOR_CONTEXT) + "\n...(truncated)" : diff;
            prContext += "\n\nDiff:\n```diff\n" + truncatedDiff + "\n```";
        }

        // Add enriched context
        String headRef = resolveHeadRef(payload);
        String prBody = payload.getIssue() != null ? payload.getIssue().getBody() : null;
        String enrichedContext = gatherAdditionalContext(owner, repo, prNumber, diff, headRef, prBody);
        if (!enrichedContext.isEmpty()) {
            prContext += "\n\n" + enrichedContext;
        }

        return prContext;
    }

    private String buildBotCommandFollowUpMessage(String commentBody, String diff) {
        if (diff == null || diff.isBlank()) {
            return commentBody;
        }
        String truncatedDiff = diff.length() > MAX_DIFF_CHARS_FOR_CONTEXT
                ? diff.substring(0, MAX_DIFF_CHARS_FOR_CONTEXT) + "\n...(truncated)"
                : diff;
        return commentBody + "\n\nCurrent pull request diff:\n```diff\n"
                + truncatedDiff + "\n```";
    }

    public void handleInlineComment(WebhookPayload payload, String promptName) {
        String owner = payload.getRepository().getOwner().getLogin();
        String repo = payload.getRepository().getName();
        Long prNumber = resolvePrNumber(payload);
        CommentId commentId = payload.getComment().getId();
        String commentBody = payload.getComment().getBody();
        String filePath = payload.getComment().getPath();
        String diffHunk = payload.getComment().getDiffHunk();
        Integer line = payload.getComment().getLine();

        log.info("Handling inline comment #{} on file {} for PR #{} in {}/{}",
                commentId, filePath, prNumber, owner, repo);

        try {
            CommentAcknowledgement.acknowledge(repositoryClient, owner, repo, commentId);

            String systemPrompt = reviewSystemPrompt;

            // Get or create session for conversation context
            ReviewSession session = sessionService.getOrCreateSession(owner, repo, prNumber, sessionPromptKey);

            // If session is empty, add PR context
            if (session.getMessages().isEmpty()) {
                String diff = fetchFilteredDiff(owner, repo, prNumber);
                String prTitle = payload.getIssue() != null ? payload.getIssue().getTitle() : "";
                String prBody = payload.getIssue() != null ? payload.getIssue().getBody() : null;
                String prContext = "This is a pull request in " + owner + "/" + repo + ".";
                if (prTitle != null && !prTitle.isBlank()) {
                    prContext += " Title: " + prTitle;
                }
                if (prBody != null && !prBody.isBlank()) {
                    prContext += "\nDescription: " + prBody;
                }
                if (diff != null && !diff.isBlank()) {
                    String truncatedDiff = diff.length() > MAX_DIFF_CHARS_FOR_CONTEXT
                            ? diff.substring(0, MAX_DIFF_CHARS_FOR_CONTEXT) + "\n...(truncated)" : diff;
                    prContext += "\n\nDiff:\n```diff\n" + truncatedDiff + "\n```";
                }

                // Add enriched context
                String headRef = resolveHeadRef(payload);
                String enrichedContext = gatherAdditionalContext(owner, repo, prNumber, diff, headRef, prBody);
                if (!enrichedContext.isEmpty()) {
                    prContext += "\n\n" + enrichedContext;
                }

                sessionService.addMessage(session, "user", prContext);
                sessionService.addMessage(session, "assistant",
                        "I've reviewed the pull request context. How can I help you?");
            }

            var formattedResponse = buildInlineCommentAndSend(filePath, diffHunk, commentBody, session, systemPrompt);
            if (line != null && line > 0) {
                try {
                    repositoryClient.postInlineReviewComment(owner, repo, prNumber,
                            filePath, line, formattedResponse);
                } catch (Exception e) {
                    log.warn("Failed to post inline reply, falling back to regular comment: {}", e.getMessage());
                    repositoryClient.postPullRequestComment(owner, repo, prNumber, formattedResponse);
                }
            } else {
                repositoryClient.postPullRequestComment(owner, repo, prNumber, formattedResponse);
            }

            // Compact context window to reduce memory/token usage
            sessionService.compactContextWindow(session);

            log.info("Inline comment handled for comment #{} on PR #{} in {}/{}",
                    commentId, prNumber, owner, repo);
        } catch (Exception e) {
            log.error("Failed to handle inline comment #{} on PR #{} in {}/{}: {}",
                    commentId, prNumber, owner, repo, e.getMessage());
            throw e;
        }
    }

    private String buildInlineCommentAndSend(String filePath, String diffHunk, String commentBody, ReviewSession session, String systemPrompt) {
        // Build context message with file/code context
        String contextMessage = buildInlineCommentContext(filePath, diffHunk, commentBody);

        // Send to AI
        List<AiMessage> history = sessionService.toAiMessages(session);
        log.debug("LLM request [chat/inline] for file '{}': history size={}, contextMessage length={}, systemPrompt length={}",
                filePath, history.size(), contextMessage.length(),
                systemPrompt != null ? systemPrompt.length() : 0);
        log.debug("LLM request [chat/inline] user message: '{}'",
                contextMessage.substring(0, Math.min(contextMessage.length(), 500)));
        String response = ask(history, contextMessage, systemPrompt, emptyResponse());
        log.debug("LLM response [chat/inline] for file '{}': length={}, preview='{}'",
                filePath, response.length(), response.substring(0, Math.min(response.length(), 500)));

        // Store in session
        sessionService.addMessage(session, "user", contextMessage);
        sessionService.addMessage(session, "assistant", response);

        // Reply inline at the same file/line if possible
        return formatBotResponse(response);
    }

    /**
     * Handles a review submitted event (action: "reviewed").
     * Gitea sends this when a user submits a review with inline comments.
     * The individual comments are NOT in the webhook payload, so we fetch them
     * from the repository API, filter for bot mentions, and respond to each.
     */
    public void handleReviewSubmitted(WebhookPayload payload, String promptName) {
        String owner = payload.getRepository().getOwner().getLogin();
        String repo = payload.getRepository().getName();
        Long prNumber = payload.getPullRequest().getNumber();

        log.info("Handling review submitted event for PR #{} in {}/{}", prNumber, owner, repo);

        List<ReviewComment> botMentionComments = findBotMentionComments(owner, repo, prNumber);
        if (botMentionComments.isEmpty()) {
            return;
        }

        try {
            String systemPrompt = reviewSystemPrompt;

            // Get or create session
            ReviewSession session = sessionService.getOrCreateSession(owner, repo, prNumber, sessionPromptKey);

            // If session is empty, add PR context
            if (session.getMessages().isEmpty()) {
                String diff = fetchFilteredDiff(owner, repo, prNumber);
                String prTitle = payload.getPullRequest().getTitle();
                String prBody = payload.getPullRequest().getBody();
                String prContext = "This is a pull request in " + owner + "/" + repo + ".";
                if (prTitle != null && !prTitle.isBlank()) {
                    prContext += " Title: " + prTitle;
                }
                if (prBody != null && !prBody.isBlank()) {
                    prContext += "\nDescription: " + prBody;
                }
                if (diff != null && !diff.isBlank()) {
                    String truncatedDiff = diff.length() > MAX_DIFF_CHARS_FOR_CONTEXT
                            ? diff.substring(0, MAX_DIFF_CHARS_FOR_CONTEXT) + "\n...(truncated)" : diff;
                    prContext += "\n\nDiff:\n```diff\n" + truncatedDiff + "\n```";
                }

                // Add enriched context
                String headRef = resolveHeadRef(payload);
                String enrichedContext = gatherAdditionalContext(owner, repo, prNumber, diff, headRef, prBody);
                if (!enrichedContext.isEmpty()) {
                    prContext += "\n\n" + enrichedContext;
                }

                sessionService.addMessage(session, "user", prContext);
                sessionService.addMessage(session, "assistant",
                        "I've reviewed the pull request context. How can I help you?");
            }

            // Process each bot-mentioning comment; one that fails does not stop the others
            List<RuntimeException> failures = new ArrayList<>();
            for (ReviewComment reviewComment : botMentionComments) {
                try {
                    processReviewComment(owner, repo, prNumber, reviewComment,
                            session, systemPrompt);
                } catch (RuntimeException e) {
                    log.error("Failed to process review comment #{} on PR #{} in {}/{}: {}",
                            reviewComment.getId(), prNumber, owner, repo, e.getMessage(), e);
                    failures.add(e);
                }
            }
            if (failures.size() == botMentionComments.size()) {
                throw new IllegalStateException(
                        "All " + failures.size() + " review comment(s) failed", failures.getLast());
            }

            // Compact context window after processing all comments
            sessionService.compactContextWindow(session);

            log.info("Review submitted event handled for PR #{} in {}/{}", prNumber, owner, repo);
        } catch (Exception e) {
            log.error("Failed to handle review submitted event for PR #{} in {}/{}: {}",
                    prNumber, owner, repo, e.getMessage());
            throw e;
        }
    }

    /**
     * The comments of the PR's latest review that mention the bot, excluding the bot's own.
     * Best effort: every submitted review arrives here, most of them not meant for the bot, so a
     * Git provider failure before any mention is known is logged and treated as "no mentions"
     * instead of failing the workflow run.
     */
    private List<ReviewComment> findBotMentionComments(String owner, String repo, Long prNumber) {
        try {
            List<Review> reviews = repositoryClient.getReviews(owner, repo, prNumber);
            if (reviews.isEmpty()) {
                log.warn("No reviews found for PR #{} in {}/{}", prNumber, owner, repo);
                return List.of();
            }

            // Take the latest review (highest ID)
            Review latestReview = reviews.stream()
                    .reduce((a, b) -> (b.getId() != null && (a.getId() == null || b.getId() > a.getId())) ? b : a)
                    .orElse(null);

            if (latestReview.getId() == null) {
                log.warn("No valid review found for PR #{} in {}/{}", prNumber, owner, repo);
                return List.of();
            }

            log.info("Processing latest review #{} for PR #{} in {}/{}", latestReview.getId(), prNumber, owner, repo);

            // Fetch comments for this review
            List<ReviewComment> comments = repositoryClient.getReviewComments(
                    owner, repo, prNumber, latestReview.getId());

            // Filter for comments that mention the bot, excluding the bot's own comments
            BotIdentity bot = new BotIdentity(botAccount.apply(owner));
            List<ReviewComment> botMentionComments = comments.stream()
                    .filter(c -> BotMention.isMentioned(c.getBody(), bot.alias()))
                    .filter(c -> !bot.hasId(c.getUserId()))
                    .toList();

            if (botMentionComments.isEmpty()) {
                log.debug("No bot-mentioning comments in review #{} for PR #{}", latestReview.getId(), prNumber);
            } else {
                log.info("Found {} bot-mentioning comment(s) in review #{} for PR #{}",
                        botMentionComments.size(), latestReview.getId(), prNumber);
            }
            return botMentionComments;
        } catch (RuntimeException e) {
            log.warn("Could not look for bot mentions in the latest review of PR #{} in {}/{}: {}",
                    prNumber, owner, repo, e.getMessage());
            return List.of();
        }
    }

    private void processReviewComment(String owner, String repo, Long prNumber,
                                      ReviewComment reviewComment, ReviewSession session,
                                      String systemPrompt) {
        CommentId commentId = reviewComment.getId();
        String filePath = reviewComment.getPath();
        String diffHunk = reviewComment.getDiffHunk();
        String commentBody = reviewComment.getBody();
        Integer line = reviewComment.getLine();

        log.info("Processing review comment #{} on file {} for PR #{}", commentId, filePath, prNumber);

        CommentAcknowledgement.acknowledge(repositoryClient, owner, repo, commentId);

        // Build context message
        var formattedResponse = buildInlineCommentAndSend(filePath, diffHunk, commentBody, session, systemPrompt);
        if (line != null && line > 0) {
            try {
                repositoryClient.postInlineReviewComment(owner, repo, prNumber,
                        filePath, line, formattedResponse);
            } catch (Exception e) {
                log.warn("Failed to post inline reply for review comment #{}, falling back to regular comment: {}",
                        commentId, e.getMessage());
                repositoryClient.postPullRequestComment(owner, repo, prNumber, formattedResponse);
            }
        } else {
            repositoryClient.postPullRequestComment(owner, repo, prNumber, formattedResponse);
        }
    }

    public void handlePrClosed(WebhookPayload payload) {
        String owner = payload.getRepository().getOwner().getLogin();
        String repo = payload.getRepository().getName();
        Long prNumber = payload.getPullRequest().getNumber();

        log.info("PR #{} in {}/{} was closed, deleting session", prNumber, owner, repo);
        sessionService.deleteSession(owner, repo, prNumber);
    }

    String formatReviewComment(String review) {
        return formatReviewComment(review, "");
    }

    String formatReviewComment(String review, String taskSuggestions) {
        StringBuilder comment = new StringBuilder("## 🤖 ").append(text("review.classic.title"))
                .append("\n\n").append(review);
        if (taskSuggestions != null && !taskSuggestions.isBlank()) {
            comment.append("\n\n---\n\n").append(taskSuggestions.strip());
        }
        return comment.append("\n\n---\n*").append(text("review.classic.footer")).append("*")
                .toString();
    }

    /**
     * Fetches and renders the advisory InsightAll section for the initial review. Any failure is
     * swallowed here: suggestions can never fail or change the code review itself.
     */
    private String taskSuggestionsSection(String owner, String repo, Long prNumber) {
        if (taskSuggestionClient == null) {
            return "";
        }
        try {
            List<TaskSuggestion> suggestions = taskSuggestionClient.fetch(owner + "/" + repo, prNumber);
            return TaskSuggestionRenderer.render(suggestions, language);
        } catch (RuntimeException e) {
            log.warn("Could not load task suggestions for PR #{} in {}/{}: {}",
                    prNumber, owner, repo, e.getMessage());
            return "";
        }
    }

    String formatBotResponse(String response) {
        return "## 🤖 " + text("review.classic.responseTitle") + "\n\n" + response
                + "\n\n---\n*" + text("review.classic.responseFooter") + "*";
    }

    private String buildPrSummaryMessage(String prTitle, String prBody) {
        StringBuilder sb = new StringBuilder();
        sb.append("I opened a pull request titled '").append(prTitle).append("'.");
        if (prBody != null && !prBody.isBlank()) {
            sb.append(" Description: ").append(prBody);
        }
        sb.append(" Please review it.");
        return sb.toString();
    }

    private String buildPrUpdateMessage(String prTitle, String diff) {
        // Truncate diff for conversation context to avoid excessively large messages
        String truncatedDiff = diff.length() > MAX_DIFF_CHARS_FOR_CONTEXT
                ? diff.substring(0, MAX_DIFF_CHARS_FOR_CONTEXT) + "\n...(truncated)" : diff;
        return "The pull request '" + prTitle + "' has been updated with new changes. " +
                "Please review the updated diff:\n```diff\n" + truncatedDiff + "\n```";
    }

    String buildInlineCommentContext(String filePath, String diffHunk, String commentBody) {
        StringBuilder sb = new StringBuilder();
        sb.append("Someone left an inline review comment on file `").append(filePath).append("`.\n\n");
        if (diffHunk != null && !diffHunk.isBlank()) {
            sb.append("Code context (diff hunk):\n```diff\n").append(diffHunk).append("\n```\n\n");
        }
        sb.append("Their comment/question:\n").append(commentBody);
        return sb.toString();
    }

    Long resolvePrNumber(WebhookPayload payload) {
        if (payload.getIssue() != null && payload.getIssue().getNumber() != null) {
            return payload.getIssue().getNumber();
        }
        if (payload.getPullRequest() != null && payload.getPullRequest().getNumber() != null) {
            return payload.getPullRequest().getNumber();
        }
        return null;
    }

    /**
     * Resolves the head branch ref from the webhook payload.
     * Tries PullRequest.head.ref first, then falls back to the default branch.
     */
    String resolveHeadRef(WebhookPayload payload) {
        if (payload.getPullRequest() != null && payload.getPullRequest().getHead() != null
                && payload.getPullRequest().getHead().getRef() != null) {
            return payload.getPullRequest().getHead().getRef();
        }
        // Fallback: try to get the default branch
        try {
            String owner = payload.getRepository().getOwner().getLogin();
            String repo = payload.getRepository().getName();
            return repositoryClient.getDefaultBranch(owner, repo);
        } catch (Exception e) {
            log.debug("Could not resolve head ref, falling back to 'main': {}", e.getMessage());
            return "main";
        }
    }

    /**
     * Gathers additional context for a PR review using the PrContextEnricher.
     * Returns an empty string if context gathering fails.
     */
    String gatherAdditionalContext(String owner, String repo, Long prNumber,
                                           String diff, String headRef, String prBody) {
        try {
            return contextEnricher.buildEnrichedContext(owner, repo, prNumber, diff, headRef, prBody);
        } catch (Exception e) {
            log.warn("Failed to gather additional context for PR #{} in {}/{}: {}",
                    prNumber, owner, repo, e.getMessage());
            return "";
        }
    }

    // ── Diff chunking (moved from AbstractAiClient) ──

    /**
     * Reviews a diff by splitting it into chunks, sending each to the AI provider,
     * and joining the results.
     */
    private String reviewDiffWithChunking(String prTitle, String prBody, String diff,
                                          String systemPrompt, String additionalContext) {
        log.info("Requesting code review from AI provider (via chunking)");
        ChunkingResult chunkingResult = splitDiffIntoChunks(diff);
        List<String> reviews = new ArrayList<>();
        int failedChunks = 0;
        Exception lastException = null;

        for (int i = 0; i < chunkingResult.chunks().size(); i++) {
            String chunk = chunkingResult.chunks().get(i);
            int chunkNumber = i + 1;
            int totalChunks = chunkingResult.chunks().size();

            try {
                String review = reviewSingleChunk(prTitle, prBody, chunk, chunkNumber, totalChunks, false,
                        systemPrompt, additionalContext);

                if (totalChunks > 1) {
                    reviews.add(chunkHeading(chunkNumber, totalChunks) + "\n" + review);
                } else {
                    reviews.add(review);
                }
            } catch (Exception e) {
                failedChunks++;
                lastException = e;
                log.warn("Review failed for chunk {}/{}: {}", chunkNumber, totalChunks, e.getMessage());
                if (totalChunks > 1) {
                    reviews.add(chunkHeading(chunkNumber, totalChunks)
                            + "\n_" + text("review.classic.chunkFailed", String.valueOf(e.getMessage())) + "_");
                }
            }
        }

        if (failedChunks > 0 && failedChunks == chunkingResult.chunks().size()) {
            throw new RuntimeException("All " + failedChunks + " chunk(s) failed during review", lastException);
        }

        if (failedChunks > 0) {
            reviews.add(text("review.classic.chunksFailed", String.valueOf(failedChunks),
                    String.valueOf(chunkingResult.chunks().size())));
        }

        if (chunkingResult.wasTruncated()) {
            reviews.add(text("review.classic.truncated", String.valueOf(maxDiffChunks)));
        }

        return String.join("\n\n", reviews);
    }

    private String chunkHeading(int chunkNumber, int totalChunks) {
        return "### " + text("review.classic.chunk", String.valueOf(chunkNumber), String.valueOf(totalChunks));
    }

    private String reviewSingleChunk(String prTitle, String prBody, String diffChunk, int chunkNumber, int totalChunks,
                                     boolean isRetry, String systemPrompt, String additionalContext) {
        try {
            return reviewSingleChunkInternal(prTitle, prBody, diffChunk, chunkNumber, totalChunks, isRetry,
                    systemPrompt, additionalContext);
        } catch (HttpClientErrorException.BadRequest e) {
            if (aiClient.isPromptTooLongError(e) && !isRetry && diffChunk.length() > retryTruncatedChunkChars) {
                log.warn("Prompt too long for chunk {}/{} (chars={}), retrying with truncated chunk (chars={})",
                        chunkNumber,
                        totalChunks,
                        diffChunk.length(),
                        retryTruncatedChunkChars);
                String truncatedChunk = truncateDiff(diffChunk, retryTruncatedChunkChars);
                return reviewSingleChunk(prTitle, prBody, truncatedChunk, chunkNumber, totalChunks, true,
                        systemPrompt, additionalContext);
            }
            throw e;
        }
    }

    private String reviewSingleChunkInternal(String prTitle, String prBody, String diffChunk,
                                             int chunkNumber, int totalChunks, boolean isRetry,
                                             String systemPrompt, String additionalContext) {
        String userMessage = buildUserMessage(prTitle, prBody, diffChunk, chunkNumber, totalChunks,
                isRetry, additionalContext);
        return ask(List.of(), userMessage, systemPrompt, emptyReview());
    }

    /**
     * Asks the model for a text answer: one turn without tools. An empty answer becomes
     * {@code emptyAnswer}, with a hint when the model used up its whole token budget.
     */
    private String ask(List<AiMessage> history, String message, String systemPrompt, String emptyAnswer) {
        ChatTurn answer = aiClient.chat(history, message, List.of(), systemPrompt, null);
        if (!answer.assistantText().isBlank()) {
            return answer.assistantText();
        }
        return answer.stopReason() == StopReason.MAX_TOKENS
                ? emptyAnswer + "\n\n_" + text("review.classic.tokenBudgetHint") + "_"
                : emptyAnswer;
    }

    ChunkingResult splitDiffIntoChunks(String diff) {
        if (diff == null || diff.isBlank()) {
            return new ChunkingResult(List.of(""), false);
        }

        List<String> chunks = new ArrayList<>();
        boolean truncated = false;
        String remaining = diff;

        while (!remaining.isEmpty() && chunks.size() < maxDiffChunks) {
            if (remaining.length() <= maxDiffCharsPerChunk) {
                chunks.add(remaining);
                remaining = "";
                break;
            }

            int splitIndex = findSplitIndex(remaining, maxDiffCharsPerChunk);
            chunks.add(remaining.substring(0, splitIndex));
            remaining = remaining.substring(splitIndex);
        }

        if (!remaining.isEmpty()) {
            truncated = true;
        }

        return new ChunkingResult(chunks, truncated);
    }

    int findSplitIndex(String text, int maxChars) {
        int candidate = text.lastIndexOf('\n', maxChars);
        if (candidate > 0) {
            return candidate;
        }
        return maxChars;
    }

    String buildUserMessage(String prTitle, String prBody, String diff, int chunkNumber, int totalChunks,
                            boolean isRetry, String additionalContext) {
        StringBuilder sb = new StringBuilder();
        sb.append("Please review the following pull request.\n\n");
        sb.append("**Title:** ").append(prTitle).append("\n");
        if (prBody != null && !prBody.isBlank()) {
            sb.append("**Description:** ").append(prBody).append("\n");
        }
        if (totalChunks > 1) {
            sb.append("**Diff chunk:** ").append(chunkNumber).append("/").append(totalChunks).append("\n");
        }
        if (isRetry) {
            sb.append("**Note:** The diff for this chunk was truncated to fit model limits.\n");
        }
        if (additionalContext != null && !additionalContext.isBlank()) {
            sb.append("\n**Additional Context:**\n").append(additionalContext).append("\n");
        }
        sb.append("\n**Diff:**\n```diff\n").append(diff).append("\n```");
        return sb.toString();
    }

    String truncateDiff(String diffChunk, int maxChars) {
        if (diffChunk.length() <= maxChars) {
            return diffChunk;
        }
        return diffChunk.substring(0, maxChars) + "\n\n# ... truncated due to model input limit ...";
    }

    record ChunkingResult(List<String> chunks, boolean wasTruncated) {}
}
