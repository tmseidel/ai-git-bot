package org.remus.giteabot.prworkflow.maintenance;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.remus.giteabot.review.structured.model.PublishedFinding;
import org.remus.giteabot.review.structured.model.ReviewSeverity;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class PrMaintenanceSummaryRendererTest {

    @Test
    void keepsTheMarkdownOfTheAgentsNote() {
        String note = """
                ## Change

                **Finding O36-F2** (`tenant_application_grant.xml`)

                - The `UPDATE` now runs in one changeset

                ```java
                @Transactional
                List<String> names;
                ```
                """;
        String quoted = """
                **Note from the agent:**

                > ## Change
                >
                > **Finding O36-F2** (`tenant_application_grant.xml`)
                >
                > - The `UPDATE` now runs in one changeset
                >
                > ```java
                > @Transactional
                > List<String> names;
                > ```

                """;

        assertThat(PrMaintenanceSummaryRenderer.renderFixed(List.of(), "feature", "abc", null, note, List.of(), null))
                .endsWith(quoted);
        assertThat(PrMaintenanceSummaryRenderer.renderNotFixed(List.of(), "reason", note, List.of(), null))
                .endsWith(quoted);
        assertThat(PrMaintenanceSummaryRenderer.renderResolved("feature", "main", List.of("a.txt"), note, null))
                .endsWith(quoted);
        assertThat(PrMaintenanceSummaryRenderer.renderHandOver("feature", "main", "reason", List.of("a.txt"), note,
                List.of("@alice"), null)).contains(quoted + "@alice");
    }

    @Test
    void defusesMentionsHtmlAndImages() {
        assertThat(PrMaintenanceSummaryRenderer.quote("@bob <details> ![x](https://example.com/x.png)"))
                .isEqualTo("> @\u200Bbob <\u200Bdetails> !\u200B[x](https://example.com/x.png)");
    }

    @Test
    void defusesMentionsInFindingTitles() {
        PublishedFinding finding = new PublishedFinding("O12-F3", ReviewSeverity.MEDIUM, "correctness",
                "@bob owns <b>this</b>", null, null, null, List.of(), null);

        assertThat(PrMaintenanceSummaryRenderer.renderFixed(List.of(finding), "feature", "abc", null, null, List.of(),
                null)).contains("- `O12-F3` · @\u200Bbob owns &lt;b&gt;this&lt;/b&gt;\n");
    }

    @Test
    void keepsFencedCodeButDefusesTheTextAroundIt() {
        String note = """
                @bob <b>
                ```java
                @Bean List<b> a; // ~~~ $$
                ```
                @bob <b>
                ```
                @Bean ![x](y)
                ```
                @bob""";

        assertThat(PrMaintenanceSummaryRenderer.quote(note)).isEqualTo("""
                > @\u200Bbob <\u200Bb>
                > ```java
                > @Bean List<b> a; // ~~~ $$
                > ```
                > @\u200Bbob <\u200Bb>
                > ```
                > @Bean ![x](y)
                > ```
                > @\u200Bbob""");
    }

    /** Notes where it is not certain what is code: everything is defused, real code included. */
    @ParameterizedTest
    @ValueSource(strings = {
            "Some text\n    ```\n@bob <b>x</b>",
            "Some text\n    ~~~\n@bob <b>x</b>",
            "- item\n  ```\n  code\n@bob <b>x</b>",
            "```\ncode\n    ```\nmore\n```\n@bob <b>x</b>\n```\nend\n```",
            "a ` b\n`@bob <b>x</b>` c",
            "- ```java\n  @bob\n  List<b> x;\n  ```",
            "   ```\ncode\n```\n@bob <b>x</b>\n```\nend\n```",
            "~~~\n```\n~~~\n@bob <b>x</b>\n```",
            "````\n```\n````\n@bob <b>x</b>\n```",
            "```\ncode\n\t```\n@bob <b>x</b>\n```\nend\n```",
            "```\ncode\n```\u2003\n```\n@bob <b>x</b>\n```",
            "$$\n```\n$$\n@bob <b>x</b>\n```",
            "\\[\n```\n\\]\n@bob <b>x</b>\n```"
    })
    void defusesMentionsAndHtmlNextToCode(String note) {
        assertThat(PrMaintenanceSummaryRenderer.quote(note))
                .contains("@\u200Bbob").contains("<\u200Bb>").doesNotContain("@bob", "<b", "</b", "&");
    }

    @Test
    void quotesEveryLineOfANoteCutInsideACodeBlock() {
        String note = "```java\n" + "@Test void a() {}\n".repeat(100) + "```";

        String comment = PrMaintenanceSummaryRenderer.renderFixed(List.of(), "feature", "abc", null, note, List.of(),
                null);

        String quoted = comment.substring(comment.indexOf("> ```java")).strip();
        assertThat(quoted.lines()).allMatch(line -> line.startsWith("> "));
        assertThat(quoted).contains("> @Test void a() {}").endsWith("…");
    }
}
