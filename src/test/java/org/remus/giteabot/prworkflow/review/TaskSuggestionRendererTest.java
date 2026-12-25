package org.remus.giteabot.prworkflow.review;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class TaskSuggestionRendererTest {

    @Test
    void rendersValidSuggestionWithEscapedTextAndConfirmLink() {
        TaskSuggestion suggestion = new TaskSuggestion(
                "Fix [login] *flow*",
                "Order <web>",
                "Diff matches & `docs`",
                "https://insightall.example.com/#/task-associations/confirm/abc");

        String rendered = TaskSuggestionRenderer.render(List.of(suggestion), null);

        assertThat(rendered)
                .startsWith("### Related tasks\n\n")
                .contains("- **Fix \\[login\\] \\*flow\\*** — Order &lt;web&gt;: "
                        + "Diff matches &amp; \\`docs\\` — [Review and confirm]"
                        + "(https://insightall.example.com/#/task-associations/confirm/abc)");
        assertThat(rendered).doesNotContain("<web>", "**flow**", "`docs`");
    }

    @Test
    void emptyOrInvalidSuggestionsProduceNoSection() {
        assertThat(TaskSuggestionRenderer.render(List.of(), null)).isEmpty();
        assertThat(TaskSuggestionRenderer.render(null, null)).isEmpty();

        List<TaskSuggestion> invalid = List.of(
                new TaskSuggestion("Task", "Project", "Evidence", "javascript:alert(1)"),
                new TaskSuggestion("Task", "Project", "Evidence", "ftp://example.com/confirm"),
                new TaskSuggestion("Task", "Project", "Evidence", "not a url"),
                new TaskSuggestion(" ", "Project", "Evidence", "https://example.com/confirm"),
                new TaskSuggestion("Task", null, "Evidence", "https://example.com/confirm"),
                new TaskSuggestion("Task", "Project", "Evidence", ""));
        assertThat(TaskSuggestionRenderer.render(invalid, null)).isEmpty();
    }

    @Test
    void rendersOnlyValidSuggestionsAndLocalizesLabels() {
        List<TaskSuggestion> suggestions = List.of(
                new TaskSuggestion("Valid task", "订单", "改动匹配",
                        "https://insightall.example.com/#/task-associations/confirm/ok"),
                new TaskSuggestion("Bad link", "订单", "改动匹配", "https://evil.example.com/a b"));

        String rendered = TaskSuggestionRenderer.render(suggestions, "zh_CN");

        assertThat(rendered)
                .startsWith("### 相关任务\n\n")
                .contains("**Valid task** — 订单: 改动匹配 — [查看并确认]"
                        + "(https://insightall.example.com/#/task-associations/confirm/ok)")
                .doesNotContain("Bad link", "evil.example.com");
    }

    @Test
    void collapsesLineBreaksSoUntrustedTextCannotAddMarkdownBlocks() {
        String rendered = TaskSuggestionRenderer.render(List.of(new TaskSuggestion(
                "Title\n\n## Injected",
                "Project",
                "Evidence\n- not a list <img src=x>",
                "https://example.com/confirm")), null);

        assertThat(rendered)
                .doesNotContain("\n##", "\n- not", "<img src=x>", "\n### Injected")
                .contains("Title ## Injected")
                .contains("Evidence - not a list &lt;img src=x&gt;");
    }
}
