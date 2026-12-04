package org.remus.giteabot.repository;

import org.junit.jupiter.api.Test;
import org.remus.giteabot.repository.model.CommentId;

import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class RepositoryApiClientIdsTest {

    @Test
    void positiveIntegralAcceptsPositiveIntegerAndLong() {
        assertThat(RepositoryApiClient.positiveIntegral(7)).isEqualTo(7L);
        assertThat(RepositoryApiClient.positiveIntegral(9_000_000_000L)).isEqualTo(9_000_000_000L);
    }

    @Test
    void positiveIntegralRejectsEverythingElse() {
        assertThat(RepositoryApiClient.positiveIntegral(null)).isNull();
        assertThat(RepositoryApiClient.positiveIntegral(0)).isNull();
        assertThat(RepositoryApiClient.positiveIntegral(-3L)).isNull();
        assertThat(RepositoryApiClient.positiveIntegral(7.0)).isNull();
        assertThat(RepositoryApiClient.positiveIntegral("7")).isNull();
    }

    @Test
    void commentIdReadsPositiveIntegralId() {
        assertThat(RepositoryApiClient.commentId(Map.of("id", 42)))
                .isEqualTo(CommentId.NumericCommentId.of(42L));
        assertThat(RepositoryApiClient.commentId(Map.of("id", 42.5))).isNull();
        assertThat(RepositoryApiClient.commentId(new HashMap<>())).isNull();
        assertThat(RepositoryApiClient.commentId(null)).isNull();
    }
}
