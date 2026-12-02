package org.remus.giteabot.notification;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.remus.giteabot.admin.RepositoryPlatformFactory;
import org.remus.giteabot.admin.entity.Bot;
import org.remus.giteabot.admin.entity.GitIntegration;
import org.remus.giteabot.event.model.WebhookPayload;
import org.remus.giteabot.repository.RepositoryApiClient;
import org.remus.giteabot.repository.model.CommentId;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class CommentAcknowledgementTest {

    @Mock private RepositoryPlatformFactory repositoryPlatformFactory;
    @Mock private RepositoryApiClient repositoryApiClient;

    private CommentAcknowledgement acknowledgement;
    private Bot bot;

    @BeforeEach
    void setUp() {
        acknowledgement = new CommentAcknowledgement(repositoryPlatformFactory);
        bot = new Bot();
        bot.setName("test-bot");
        bot.setGitIntegration(new GitIntegration());
    }

    @Test
    void acknowledge_addsEyesReactionToTheTriggeringComment() {
        when(repositoryPlatformFactory.getApiClient(any())).thenReturn(repositoryApiClient);

        acknowledgement.acknowledge(bot, commentPayload());

        verify(repositoryApiClient).addReaction("Test", "my-repo", CommentId.NumericCommentId.of(77L), "eyes");
    }

    @Test
    void acknowledge_reactionFailure_isSwallowed() {
        when(repositoryPlatformFactory.getApiClient(any())).thenReturn(repositoryApiClient);
        doThrow(new RuntimeException("reaction api down"))
                .when(repositoryApiClient).addReaction(any(), any(), any(), any());

        assertDoesNotThrow(() -> acknowledgement.acknowledge(bot, commentPayload()));
    }

    @Test
    void acknowledge_payloadWithoutComment_isIgnored() {
        WebhookPayload payload = commentPayload();
        payload.setComment(null);

        acknowledgement.acknowledge(bot, payload);

        verifyNoInteractions(repositoryPlatformFactory);
    }

    @Test
    void acknowledge_payloadWithoutRepositoryOwner_isIgnored() {
        WebhookPayload payload = commentPayload();
        payload.getRepository().setOwner(null);

        acknowledgement.acknowledge(bot, payload);

        verifyNoInteractions(repositoryPlatformFactory);
    }

    @Test
    void acknowledge_clientResolutionFailure_isSwallowed() {
        when(repositoryPlatformFactory.getApiClient(any())).thenThrow(new IllegalStateException("no integration"));

        assertDoesNotThrow(() -> acknowledgement.acknowledge(bot, commentPayload()));
    }

    @Test
    void acknowledgeWithClient_addsEyesReactionAndSwallowsFailures() {
        CommentId commentId = CommentId.NumericCommentId.of(9L);

        CommentAcknowledgement.acknowledge(repositoryApiClient, "Test", "my-repo", commentId);
        verify(repositoryApiClient).addReaction("Test", "my-repo", commentId, "eyes");

        doThrow(new RuntimeException("reaction api down"))
                .when(repositoryApiClient).addReaction(any(), any(), any(), any());
        assertDoesNotThrow(() -> CommentAcknowledgement.acknowledge(repositoryApiClient, "Test", "my-repo", commentId));
    }

    private static WebhookPayload commentPayload() {
        WebhookPayload payload = new WebhookPayload();
        WebhookPayload.Repository repository = new WebhookPayload.Repository();
        repository.setName("my-repo");
        WebhookPayload.Owner owner = new WebhookPayload.Owner();
        owner.setLogin("Test");
        repository.setOwner(owner);
        payload.setRepository(repository);
        WebhookPayload.Comment comment = new WebhookPayload.Comment();
        comment.setId(CommentId.NumericCommentId.of(77L));
        payload.setComment(comment);
        return payload;
    }
}
