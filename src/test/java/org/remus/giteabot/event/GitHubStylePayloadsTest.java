package org.remus.giteabot.event;

import org.junit.jupiter.api.Test;
import org.remus.giteabot.event.model.WebhookPayload;
import org.remus.giteabot.repository.model.CommentId;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class GitHubStylePayloadsTest {

    private static Map<String, Object> user(long id, String login) {
        return Map.of("id", id, "login", login);
    }

    @Test
    void owner_readsLoginAndFallsBackToGiteasUsername() {
        assertThat(GitHubStylePayloads.owner(user(1, "octocat")).getLogin()).isEqualTo("octocat");
        WebhookPayload.Owner gitea = GitHubStylePayloads.owner(Map.of("id", 2, "username", "gitea-user"));
        assertThat(gitea.getLogin()).isEqualTo("gitea-user");
        assertThat(GitHubStylePayloads.owner(null)).isNull();
        assertThat(GitHubStylePayloads.owners(null)).isNull();
        assertThat(GitHubStylePayloads.owners(List.of(user(1, "a"), user(2, "b"))))
                .extracting(WebhookPayload.Owner::getLogin).containsExactly("a", "b");
    }

    @Test
    void repository_mapsIdNamesAndOwner() {
        WebhookPayload.Repository repository = GitHubStylePayloads.repository(Map.of(
                "id", 5, "name", "repo", "full_name", "acme/repo", "owner", user(1, "acme")));

        assertThat(repository.getId()).isEqualTo(5L);
        assertThat(repository.getName()).isEqualTo("repo");
        assertThat(repository.getFullName()).isEqualTo("acme/repo");
        assertThat(repository.getOwner().getLogin()).isEqualTo("acme");
        assertThat(GitHubStylePayloads.repository(null)).isNull();
    }

    @Test
    void pullRequest_mapsEveryField() {
        WebhookPayload.PullRequest pr = GitHubStylePayloads.pullRequest(Map.ofEntries(
                Map.entry("id", 100), Map.entry("number", 7), Map.entry("title", "T"), Map.entry("body", "B"),
                Map.entry("state", "open"), Map.entry("merged", false), Map.entry("diff_url", "https://x/7.diff"),
                Map.entry("user", user(1, "author")), Map.entry("assignee", user(2, "bot")),
                Map.entry("assignees", List.of(user(2, "bot"))),
                Map.entry("requested_reviewers", List.of(user(3, "rev"))),
                Map.entry("head", Map.of("ref", "feature", "sha", "abc")),
                Map.entry("base", Map.of("ref", "main", "sha", "def"))));

        assertThat(pr.getId()).isEqualTo(100L);
        assertThat(pr.getNumber()).isEqualTo(7L);
        assertThat(pr.getTitle()).isEqualTo("T");
        assertThat(pr.getBody()).isEqualTo("B");
        assertThat(pr.getState()).isEqualTo("open");
        assertThat(pr.getMerged()).isFalse();
        assertThat(pr.getDiffUrl()).isEqualTo("https://x/7.diff");
        assertThat(pr.getUser().getLogin()).isEqualTo("author");
        assertThat(pr.getAssignee().getLogin()).isEqualTo("bot");
        assertThat(pr.getAssignees()).extracting(WebhookPayload.Owner::getLogin).containsExactly("bot");
        assertThat(pr.getRequestedReviewers()).extracting(WebhookPayload.Owner::getLogin).containsExactly("rev");
        assertThat(pr.getHead().getRef()).isEqualTo("feature");
        assertThat(pr.getHead().getSha()).isEqualTo("abc");
        assertThat(pr.getBase().getRef()).isEqualTo("main");
        assertThat(GitHubStylePayloads.pullRequest(null)).isNull();
    }

    @Test
    void pullRequest_leavesMissingFieldsNull() {
        WebhookPayload.PullRequest pr = GitHubStylePayloads.pullRequest(Map.of("number", 7));

        assertThat(pr.getMerged()).isNull();
        assertThat(pr.getHead()).isNull();
        assertThat(pr.getAssignees()).isNull();
    }

    @Test
    void comment_mapsConversationAndReviewComments() {
        WebhookPayload.Comment conversation = GitHubStylePayloads.comment(
                Map.of("id", 11, "body", "hi", "user", user(1, "u")));
        assertThat(conversation.getId()).isEqualTo(CommentId.NumericCommentId.of(11L));
        assertThat(conversation.getBody()).isEqualTo("hi");
        assertThat(conversation.getUser().getLogin()).isEqualTo("u");
        assertThat(conversation.getPath()).isNull();
        assertThat(conversation.getLine()).isNull();

        WebhookPayload.Comment inline = GitHubStylePayloads.comment(Map.of("id", 12, "body", "fix",
                "path", "src/A.java", "diff_hunk", "@@ -1 +1 @@", "line", 3, "pull_request_review_id", 99));
        assertThat(inline.getPath()).isEqualTo("src/A.java");
        assertThat(inline.getDiffHunk()).isEqualTo("@@ -1 +1 @@");
        assertThat(inline.getLine()).isEqualTo(3);
        assertThat(inline.getPullRequestReviewId()).isEqualTo(99L);
        assertThat(GitHubStylePayloads.comment(null)).isNull();
    }
}
