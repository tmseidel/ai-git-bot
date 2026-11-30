package org.remus.giteabot.agent.tools.builtin.context;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.remus.giteabot.agent.tools.builtin.ToolCommandRunner;
import org.remus.giteabot.agent.validation.PathRejectedException;
import org.remus.giteabot.agent.validation.ToolResult;
import org.remus.giteabot.agent.validation.Workspace;
import org.remus.giteabot.config.AgentConfigProperties;
import org.remus.giteabot.util.ProcessSupport;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

/** Focused tests of {@link SearchTool}. */
class SearchToolTest {

    private final SearchTool tool = new SearchTool(new ToolCommandRunner(new AgentConfigProperties()));

    @TempDir
    Path tempDir;

    private Logger toolLogger;
    private ListAppender<ILoggingEvent> logEvents;

    @BeforeEach
    void requireRipgrep() {
        Assumptions.assumeTrue(ProcessSupport.isOnPath(Ripgrep.BINARY), "ripgrep (rg) is not installed");
    }

    @BeforeEach
    void attachLogAppender() {
        toolLogger = (Logger) LoggerFactory.getLogger(SearchTool.class);
        logEvents = new ListAppender<>();
        logEvents.start();
        toolLogger.addAppender(logEvents);
    }

    @AfterEach
    void detachLogAppender() {
        toolLogger.detachAppender(logEvents);
    }

    @Test
    void searchesWorkspace() throws IOException {
        Path file = tempDir.resolve("src/Config.java");
        Files.createDirectories(file.getParent());
        Files.writeString(file, """
                class Config {
                    private ConfigService service;
                }
                """);

        ToolResult result = tool.execute(Workspace.unmanaged(tempDir), List.of("ConfigService", "src"));

        assertThat(result.success()).isTrue();
        assertThat(result.output()).contains("src/Config.java\n2:    private ConfigService service;");
    }

    @Test
    void alternationUsesAPlainPipeAndAnEscapedPipeIsLiteralAsInRipgrep() throws IOException {
        Path file = tempDir.resolve("src/GiteaWebhookHandler.java");
        Files.createDirectories(file.getParent());
        Files.writeString(file, """
                class GiteaWebhookHandler {
                    void handleBotCommand() {}
                    void handleInlineComment() {}
                    // | a | table |
                }
                """);

        ToolResult alternation = tool.execute(Workspace.unmanaged(tempDir), List.of("handleBotCommand|handleInlineComment", "src", "-n"));
        ToolResult literalPipe = tool.execute(Workspace.unmanaged(tempDir), List.of("a \\| table", "src"));

        assertThat(alternation.output()).isEqualTo("""
                src/GiteaWebhookHandler.java
                2:    void handleBotCommand() {}
                3:    void handleInlineComment() {}""");
        assertThat(literalPipe.output()).isEqualTo("src/GiteaWebhookHandler.java\n4:    // | a | table |");
    }

    @Test
    void supportsCombinedCaseInsensitiveFlags() throws IOException {
        Path file = tempDir.resolve("src/ReviewNotes.java");
        Files.createDirectories(file.getParent());
        Files.writeString(file, """
                class ReviewNotes {
                    String value = "Clarifying question";
                }
                """);

        ToolResult result = tool.execute(Workspace.unmanaged(tempDir), List.of("clarifying", "src", "-in"));

        assertThat(result.success()).isTrue();
        assertThat(result.output()).contains("src/ReviewNotes.java\n2:    String value = \"Clarifying question\";");
    }

    @Test
    void supportsIncludeGlobAndListFilesMode() throws IOException {
        Files.createDirectories(tempDir.resolve("src"));
        Files.writeString(tempDir.resolve("src/BotWebhookService.java"), "class BotWebhookService { String author = \"tom\"; }");
        Files.writeString(tempDir.resolve("src/notes.txt"), "author mention in text file");

        ToolResult result = tool.execute(Workspace.unmanaged(tempDir), List.of("author", "src", "--include=*.java", "-l"));

        assertThat(result.success()).isTrue();
        assertThat(result.output()).isEqualTo("src/BotWebhookService.java");
    }

    @Test
    void acceptsFlagsBeforeThePattern() throws IOException {
        Files.createDirectories(tempDir.resolve("src"));
        Files.writeString(tempDir.resolve("src/OrderExporter.java"), "class OrderExporter {}\n");
        Files.writeString(tempDir.resolve("src/Discount.java"), "class Discount {}\n");

        ToolResult flagFirst = tool.execute(Workspace.unmanaged(tempDir), List.of("-i", "orderexporter"));
        ToolResult alternation = tool.execute(Workspace.unmanaged(tempDir), List.of("-i", "exporter|discount", "src"));
        ToolResult withContext = tool.execute(Workspace.unmanaged(tempDir), List.of("-C", "2", "-n", "Discount", "src"));

        assertThat(flagFirst.success()).isTrue();
        assertThat(flagFirst.output()).contains("src/OrderExporter.java\n1:");
        assertThat(alternation.output()).contains("src/OrderExporter.java\n1:").contains("src/Discount.java\n1:");
        assertThat(withContext.output()).contains("src/Discount.java\n1:").doesNotContain("OrderExporter");
    }

    @Test
    void filesListsFilesWithPathAndGlob() throws IOException {
        Files.createDirectories(tempDir.resolve("src"));
        Files.createDirectories(tempDir.resolve(".git"));
        Files.writeString(tempDir.resolve("src/A.java"), "class A {}\n");
        Files.writeString(tempDir.resolve("src/notes.md"), "notes\n");
        Files.writeString(tempDir.resolve(".reviewignore"), "*.lock\n");
        Files.writeString(tempDir.resolve(".git/HEAD"), "ref: refs/heads/main\n");

        ToolResult all = tool.execute(Workspace.unmanaged(tempDir), List.of("--files"));
        ToolResult inSrc = tool.execute(Workspace.unmanaged(tempDir), List.of("--files", "src"));
        ToolResult javaOnly = tool.execute(Workspace.unmanaged(tempDir), List.of("--files", "-g", "*.java"));
        ToolResult none = tool.execute(Workspace.unmanaged(tempDir), List.of("--files", "-g", "*.kt"));

        assertThat(all.success()).isTrue();
        assertThat(all.output()).contains(".reviewignore").contains("src/A.java").contains("src/notes.md")
                .doesNotContain(".git/HEAD");
        assertThat(inSrc.output()).contains("src/A.java").contains("src/notes.md").doesNotContain(".reviewignore");
        assertThat(javaOnly.output()).isEqualTo("src/A.java");
        assertThat(none.output()).isEqualTo("No files found.");
    }

    @Test
    void explicitPatternAndDashPatterns() throws IOException {
        Files.createDirectories(tempDir.resolve("src"));
        Files.writeString(tempDir.resolve("src/Notes.md"), "a -> b\n-flag text\n");

        ToolResult arrow = tool.execute(Workspace.unmanaged(tempDir), List.of("->", "src"));
        ToolResult explicit = tool.execute(Workspace.unmanaged(tempDir), List.of("src", "-e", "-flag"));
        ToolResult flagsOnly = tool.execute(Workspace.unmanaged(tempDir), List.of("-i", "-n"));

        assertThat(arrow.output()).contains("src/Notes.md\n1:");
        assertThat(explicit.output()).contains("src/Notes.md\n2:");
        assertThat(flagsOnly.success()).isFalse();
        assertThat(flagsOnly.error()).contains("requires at least a pattern");
    }

    @Test
    void repeatedRegexpPatternsAreOred() throws IOException {
        Files.createDirectories(tempDir.resolve("sub"));
        Files.writeString(tempDir.resolve("A.txt"), "foo here\nbar there\nbaz\n");
        Files.writeString(tempDir.resolve("sub/B.txt"), "foo\n");
        Files.writeString(tempDir.resolve("Lit.txt"), "a.b\naxb\nc+d\ncd\n");

        ToolResult both = tool.execute(Workspace.unmanaged(tempDir), List.of("-e", "foo", "-e", "bar", "A.txt"));
        ToolResult pathFirst = tool.execute(Workspace.unmanaged(tempDir), List.of("sub", "-e", "foo"));
        ToolResult longForm = tool.execute(Workspace.unmanaged(tempDir), List.of("sub", "--regexp=foo"));
        ToolResult fixed = tool.execute(Workspace.unmanaged(tempDir), List.of("-F", "-e", "a.b", "-e", "c+d", "Lit.txt"));

        assertThat(both.output()).isEqualTo("A.txt\n1:foo here\n2:bar there");
        assertThat(pathFirst.output()).isEqualTo("sub/B.txt\n1:foo");
        assertThat(longForm.output()).isEqualTo("sub/B.txt\n1:foo");
        assertThat(fixed.output()).isEqualTo("Lit.txt\n1:a.b\n3:c+d");
    }

    @Test
    void invalidRegexIsSearchedLiterallyAndSaysSo() throws IOException {
        Path file = tempDir.resolve("src/Config.java");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "void reviewPullRequest(A a) {}\n");

        ToolResult hit = tool.execute(Workspace.unmanaged(tempDir), List.of("reviewPullRequest(", "src"));
        ToolResult miss = tool.execute(Workspace.unmanaged(tempDir), List.of("nope(", "src"));

        assertThat(hit.success()).isTrue();
        assertThat(hit.output()).contains("not a valid regex").contains("literal")
                .contains("src/Config.java\n1:void reviewPullRequest(A a) {}");
        assertThat(miss.output()).contains("not a valid regex").contains("No matches found");
    }

    @Test
    void validRegexHasNoLiteralNote() throws IOException {
        Path file = tempDir.resolve("src/Config.java");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "class Config {}\n");

        ToolResult result = tool.execute(Workspace.unmanaged(tempDir), List.of("Config", "src"));

        assertThat(result.output()).doesNotContain("not a valid regex");
    }

    @Test
    void capsMatchesPerFileUnlessOneFileIsSearchedOrMaxCountIsGiven() throws IOException {
        Files.createDirectories(tempDir.resolve("src"));
        Files.writeString(tempDir.resolve("src/Snapshot.pcf"), "prune: true\n".repeat(12));
        Files.writeString(tempDir.resolve("src/App.pkl"), "prune = true\n");

        ToolResult wide = tool.execute(Workspace.unmanaged(tempDir), List.of("prune", "src"));
        ToolResult oneFile = tool.execute(Workspace.unmanaged(tempDir), List.of("prune", "src/Snapshot.pcf"));
        ToolResult more = tool.execute(Workspace.unmanaged(tempDir), List.of("-m", "8", "prune", "src"));
        ToolResult fewer = tool.execute(Workspace.unmanaged(tempDir), List.of("--max-count=2", "prune", "src/Snapshot.pcf"));
        ToolResult exactly = tool.execute(Workspace.unmanaged(tempDir), List.of("-m", "12", "prune", "src"));
        ToolResult filesOnly = tool.execute(Workspace.unmanaged(tempDir), List.of("-l", "prune", "src"));

        assertThat(wide.output()).isEqualTo("""
                src/App.pkl
                1:prune = true

                src/Snapshot.pcf (showing 5 of 5+)
                1:prune: true
                2:prune: true
                3:prune: true
                4:prune: true
                5:prune: true

                6 matches in 2 files; 1 file cut at 5 matches per file, pass -m N to see more.""");
        assertThat(oneFile.output().lines()).hasSize(13).first().isEqualTo("src/Snapshot.pcf");
        assertThat(more.output()).contains("src/Snapshot.pcf (showing 8 of 8+)\n1:prune: true")
                .contains("\n8:prune: true\n").doesNotContain("9:prune");
        assertThat(fewer.output()).startsWith("src/Snapshot.pcf (showing 2 of 2+)\n1:prune: true\n2:prune: true\n\n");
        // as many matches as the limit: nothing is left out, so nothing is marked
        assertThat(exactly.output()).doesNotContain("showing").doesNotContain("cut at");
        assertThat(filesOnly.output().lines()).containsExactly("src/App.pkl", "src/Snapshot.pcf");
    }

    @Test
    void saysSoWhenItStopsAtTheResultCap() throws IOException {
        Files.createDirectories(tempDir.resolve("src"));
        Files.writeString(tempDir.resolve("src/Big.txt"), "needle\n".repeat(250));
        Files.writeString(tempDir.resolve("src/Small.txt"), "needle\n".repeat(3));

        ToolResult capped = tool.execute(Workspace.unmanaged(tempDir), List.of("needle", "src/Big.txt"));
        ToolResult complete = tool.execute(Workspace.unmanaged(tempDir), List.of("needle", "src/Small.txt"));

        assertThat(capped.output().lines().findFirst()).contains(SearchTool.SEARCH_CAPPED_NOTE);
        assertThat(capped.output().lines().filter(l -> l.matches("\\d+:needle"))).hasSize(200);
        assertThat(capped.output()).contains("src/Big.txt (showing 200 of 200+)\n");
        assertThat(complete.output()).doesNotContain(SearchTool.SEARCH_CAPPED_NOTE);
    }

    @Test
    void doesNotSayCappedForExactlyAsManyMatchesAsTheCap() throws IOException {
        Files.createDirectories(tempDir.resolve("src"));
        Files.writeString(tempDir.resolve("src/Exact.txt"), "needle\n".repeat(200));
        Files.writeString(tempDir.resolve("src/One.txt"), "needle\n".repeat(201));

        ToolResult exact = tool.execute(Workspace.unmanaged(tempDir), List.of("needle", "src/Exact.txt"));
        ToolResult over = tool.execute(Workspace.unmanaged(tempDir), List.of("needle", "src/One.txt"));

        assertThat(exact.output().lines().filter(l -> l.matches("\\d+:needle"))).hasSize(200);
        assertThat(exact.output()).doesNotContain(SearchTool.SEARCH_CAPPED_NOTE).doesNotContain("showing");
        assertThat(over.output()).startsWith(SearchTool.SEARCH_CAPPED_NOTE);
    }

    @Test
    void searchesEveryGivenPathLikeRipgrep() throws IOException {
        Files.createDirectories(tempDir.resolve("doc"));
        Files.createDirectories(tempDir.resolve("prompts"));
        Files.writeString(tempDir.resolve("doc/AGENT.md"), "use rg here\n");
        Files.writeString(tempDir.resolve("doc/TOOLS.md"), "rg and find\n");
        Files.writeString(tempDir.resolve("prompts/review.md"), "nothing\n");

        // with -e every positional is a path
        ToolResult all = tool.execute(Workspace.unmanaged(tempDir), List.of("-e", "rg ", "prompts", "doc/AGENT.md", "doc/TOOLS.md"));
        // a second pattern passed as a path: reported as not found, the other path is still searched
        ToolResult secondPattern = tool.execute(Workspace.unmanaged(tempDir), List.of("rg", "doc", "find|grep"));
        ToolResult noneExists = tool.execute(Workspace.unmanaged(tempDir), List.of("rg", "gone", "missing"));
        ToolResult overlapping = tool.execute(Workspace.unmanaged(tempDir), List.of("find", "doc", "doc/TOOLS.md"));
        ToolResult listing = tool.execute(Workspace.unmanaged(tempDir), List.of("--files", "prompts", "doc/AGENT.md"));

        assertThat(all.output()).contains("doc/AGENT.md\n1:use rg here", "doc/TOOLS.md\n1:rg and find")
                .doesNotContain("Not searched");
        assertThat(secondPattern.success()).isTrue();
        assertThat(secondPattern.output()).startsWith("Not searched, path not found: find|grep")
                .contains("doc/AGENT.md\n1:");
        assertThat(noneExists.success()).isFalse();
        assertThat(noneExists.error()).isEqualTo("Path not found: gone, missing");
        assertThat(overlapping.output()).isEqualTo("doc/TOOLS.md\n1:rg and find");
        assertThat(listing.output()).isEqualTo("doc/AGENT.md\nprompts/review.md");
    }

    @Test
    void maxDepthLimitsTheSearchAndTheFileList() throws IOException {
        Files.createDirectories(tempDir.resolve("sub/deep"));
        Files.writeString(tempDir.resolve("Top.txt"), "needle\n");
        Files.writeString(tempDir.resolve("sub/deep/Low.txt"), "needle\n");

        ToolResult shallow = tool.execute(Workspace.unmanaged(tempDir), List.of("-d", "1", "needle"));
        ToolResult deep = tool.execute(Workspace.unmanaged(tempDir), List.of("--max-depth=3", "needle"));
        ToolResult files = tool.execute(Workspace.unmanaged(tempDir), List.of("--files", "--maxdepth", "1"));
        ToolResult bad = tool.execute(Workspace.unmanaged(tempDir), List.of("-d", "x", "needle"));

        assertThat(shallow.output()).contains("Top.txt\n1:").doesNotContain("Low.txt");
        assertThat(deep.output()).contains("Top.txt\n1:").contains("sub/deep/Low.txt\n1:");
        assertThat(files.output()).isEqualTo("Top.txt");
        assertThat(bad.success()).isFalse();
        assertThat(bad.error()).startsWith("-d needs a non-negative number, got 'x'.");
    }

    @Test
    void printsContextLinesLikeRipgrep() throws IOException {
        Files.writeString(tempDir.resolve("A.txt"), "l1\nl2\nhit3\nl4\nl5\nl6\nl7\nhit8\nl9\n");
        Files.writeString(tempDir.resolve("B.txt"), "hit1\nb2\n");

        ToolResult after = tool.execute(Workspace.unmanaged(tempDir), List.of("-A", "1", "hit", "A.txt"));
        ToolResult around = tool.execute(Workspace.unmanaged(tempDir), List.of("-C2", "hit", "A.txt"));
        ToolResult longForm = tool.execute(Workspace.unmanaged(tempDir), List.of("--before-context=1", "hit3", "A.txt"));
        ToolResult twoFiles = tool.execute(Workspace.unmanaged(tempDir), List.of("-B", "1", "hit[13]", "-g", "*.txt"));

        assertThat(after.output().lines()).containsExactly(
                "A.txt", "3:hit3", "4-l4", "--", "8:hit8", "9-l9");
        // overlapping windows merge into one group without a separator
        assertThat(around.output().lines()).containsExactly(
                "A.txt", "1-l1", "2-l2", "3:hit3", "4-l4", "5-l5", "6-l6", "7-l7", "8:hit8", "9-l9");
        assertThat(longForm.output().lines()).containsExactly("A.txt", "2-l2", "3:hit3");
        // a blank line between files, as ripgrep prints them with headings
        assertThat(twoFiles.output().lines()).containsExactly("A.txt", "2-l2", "3:hit3", "", "B.txt", "1:hit1");
    }

    @Test
    void specificContextWinsAndLargeValuesAreClamped() throws IOException {
        StringBuilder content = new StringBuilder();
        for (int i = 1; i <= 30; i++) {
            content.append(i == 15 ? "hit" : "l" + i).append('\n');
        }
        Files.writeString(tempDir.resolve("A.txt"), content);

        ToolResult mixed = tool.execute(Workspace.unmanaged(tempDir), List.of("-A", "0", "-C", "1", "hit", "A.txt"));
        ToolResult huge = tool.execute(Workspace.unmanaged(tempDir), List.of("-C", "500", "hit", "A.txt"));

        assertThat(mixed.output().lines()).containsExactly("A.txt", "14-l14", "15:hit");
        int max = SearchRequest.MAX_SEARCH_CONTEXT_LINES;
        assertThat(huge.output().lines()).hasSize(2 * max + 2)
                .startsWith("A.txt", (15 - max) + "-l" + (15 - max));
    }

    @Test
    void anArgumentErrorIsAFailedResultCarryingTheMessage() throws IOException {
        Files.writeString(tempDir.resolve("A.txt"), "foo\n");

        ToolResult result = tool.execute(Workspace.unmanaged(tempDir), List.of("-z", "foo"));

        assertThat(result.success()).isFalse();
        assertThat(result.error()).startsWith("Unsupported flag -z.").contains(SearchRequest.SEARCH_SUPPORTED_FLAGS);
    }

    @Test
    void onlyMatchingPrintsEachMatchLikeRipgrep() throws IOException {
        Files.writeString(tempDir.resolve("list.html"), """
                <td>${entry.model}</td><td>${entry.tokens}</td>
                <p>static text</p>
                <td>${entry.cost}</td>
                """);

        ToolResult only = tool.execute(Workspace.unmanaged(tempDir), List.of("-o", "\\$\\{entry\\.[a-zA-Z]+", "list.html"));
        ToolResult longForm = tool.execute(Workspace.unmanaged(tempDir), List.of("--only-matching", "entry\\.cost", "list.html"));
        ToolResult withContext = tool.execute(Workspace.unmanaged(tempDir), List.of("-o", "-B", "1", "entry\\.cost", "list.html"));
        ToolResult emptyMatches = tool.execute(Workspace.unmanaged(tempDir), List.of("-o", "q*", "list.html"));

        assertThat(only.output()).isEqualTo("""
                list.html
                1:${entry.model
                1:${entry.tokens
                3:${entry.cost""");
        assertThat(longForm.output()).isEqualTo("list.html\n3:entry.cost");
        // as in ripgrep, context lines stay whole
        assertThat(withContext.output()).isEqualTo("list.html\n2-<p>static text</p>\n3:entry.cost");
        // as in ripgrep, a pattern that matches only the empty string prints its empty matches
        assertThat(emptyMatches.output().lines()).first().isEqualTo("list.html");
        assertThat(emptyMatches.output().lines().skip(1)).isNotEmpty().allMatch(l -> l.matches("\\d+:"));
    }

    @Test
    void globsFilterTheSearchAndTheFileList() throws IOException {
        Files.createDirectories(tempDir.resolve("src/main"));
        Files.createDirectories(tempDir.resolve("src/test"));
        Files.writeString(tempDir.resolve("src/main/Router.java"), "pr-diff\n");
        Files.writeString(tempDir.resolve("src/test/RouterTest.java"), "pr-diff\n");
        Files.writeString(tempDir.resolve("NOTES.md"), "pr-diff\n");

        ToolResult search = tool.execute(Workspace.unmanaged(tempDir), List.of("pr-diff", "-g", "*.java", "-g", "!**/test/**"));
        ToolResult listing = tool.execute(Workspace.unmanaged(tempDir), List.of("--files", "-g", "!*.md"));

        assertThat(search.output()).isEqualTo("src/main/Router.java\n1:pr-diff");
        assertThat(listing.output().lines()).containsExactly("src/main/Router.java", "src/test/RouterTest.java");
    }

    @Test
    void notesSurviveTheCutOfALongOutput() throws IOException {
        // 60 files x 3 matching lines of about 80 chars: over the 10,000-character output limit, but under the
        // 200-result search cap
        Files.createDirectories(tempDir.resolve("big"));
        for (int i = 0; i < 60; i++) {
            Files.writeString(tempDir.resolve("big/F" + i + ".txt"), ("needle " + "x".repeat(60) + "\n").repeat(3));
        }

        ToolResult search = tool.execute(Workspace.unmanaged(tempDir), List.of("needle", "big", "gone"));

        assertThat(search.outputTruncated()).isTrue();
        assertThat(search.output()).startsWith("Not searched, path not found: gone\n");
    }

    @Test
    void skipsBinaryFilesInTreeInsteadOfFailing() throws IOException {
        Path src = tempDir.resolve("src");
        Files.createDirectories(src.resolve("wwwroot"));
        Files.writeString(src.resolve("Index.cshtml"), "<input id=\"hide-passed-rows-checkbox\" />\n");
        // PNG header: NUL byte marks it binary, and the bytes are not valid UTF-8 either.
        Files.write(src.resolve("wwwroot/logo.png"), new byte[]{(byte) 0x89, 'P', 'N', 'G', 0x00, 0x01, (byte) 0xFF});

        ToolResult result = tool.execute(Workspace.unmanaged(tempDir), List.of("hide-passed-rows-checkbox", "src"));

        assertThat(result.success()).isTrue();
        assertThat(result.output()).contains("src/Index.cshtml\n1:");
        assertThat(result.output()).doesNotContain("logo.png");
    }

    @Test
    void doesNotFailOnNonUtf8TextFile() throws IOException {
        Path src = tempDir.resolve("src");
        Files.createDirectories(src);
        Files.writeString(src.resolve("Index.cshtml"), "<input id=\"hide-passed-rows-checkbox\" />\n");
        // 0xE9 is latin-1 'é' and invalid UTF-8.
        Files.writeString(src.resolve("legacy.txt"),
                "café: hide-passed-rows-checkbox", StandardCharsets.ISO_8859_1);

        ToolResult result = tool.execute(Workspace.unmanaged(tempDir), List.of("hide-passed-rows-checkbox", "src"));

        assertThat(result.success()).isTrue();
        assertThat(result.output()).contains("src/Index.cshtml\n1:");
        assertThat(result.output()).contains("src/legacy.txt\n1:");
    }

    @Test
    void zeroHits_succeedsWithNoMatchesMessage() throws IOException {
        Files.createDirectories(tempDir.resolve("src"));
        Files.writeString(tempDir.resolve("src/Index.cshtml"), "nothing relevant here\n");

        ToolResult result = tool.execute(Workspace.unmanaged(tempDir), List.of("hide-passed-rows-checkbox", "src"));

        assertThat(result.success()).isTrue();
        assertThat(result.output()).startsWith("No matches found for pattern: hide-passed-rows-checkbox");
    }

    @Test
    void missingPattern_logsOneLineWithReason() throws Exception {
        ToolResult result = tool.execute(Workspace.unmanaged(tempDir), List.of());

        assertThat(result.success()).isFalse();
        assertThat(searchLogLines()).singleElement().satisfies(line ->
                assertThat(line).contains("no pattern argument"));
    }

    @Test
    void missingPath_logsOneLineWithPathAndReason() throws Exception {
        ToolResult result = tool.execute(Workspace.unmanaged(tempDir), List.of("needle", "src/missing"));

        assertThat(result.success()).isFalse();
        assertThat(searchLogLines()).singleElement().satisfies(line ->
                assertThat(line).contains("src/missing").contains("not found"));
    }

    @Test
    void aSingleRejectedPathIsThrownForTheServiceToReport() {
        assertThatThrownBy(() -> tool.execute(Workspace.unmanaged(tempDir), List.of("needle", "../outside")))
                .isInstanceOf(PathRejectedException.class)
                .hasMessageContaining("traversal");
    }

    @Test
    void aRejectedPathAmongSeveralIsANoteAndLoggedOnce() throws Exception {
        Files.writeString(tempDir.resolve("A.txt"), "needle\n");

        ToolResult result = tool.execute(Workspace.unmanaged(tempDir), List.of("needle", "../outside", "A.txt"));

        assertThat(result.success()).isTrue();
        assertThat(result.output()).startsWith("Not searched, path not found: ../outside (")
                .contains("A.txt\n1:needle");
        assertThat(searchLogLines()).singleElement().satisfies(line ->
                assertThat(line).contains("../outside").contains("traversal"));
    }

    /** INFO-and-above messages the service logged about the {@code rg} tool. */
    private List<String> searchLogLines() {
        return logEvents.list.stream()
                .filter(e -> e.getLevel().isGreaterOrEqual(Level.INFO))
                .map(ILoggingEvent::getFormattedMessage)
                .filter(m -> m.startsWith("rg: "))
                .toList();
    }

    @Test
    void skipsGitInternalsDuringSearch() throws IOException {
        Files.createDirectories(tempDir.resolve(".git"));
        Files.writeString(tempDir.resolve(".git/config"), "token=should-not-be-visible");

        ToolResult result = tool.execute(Workspace.unmanaged(tempDir), List.of("should-not-be-visible", "."));

        assertThat(result.success()).isTrue();
        assertThat(result.output()).doesNotContain(".git/config");
    }

    @Test
    void skipsLeafSymlinks() throws IOException {
        Path workspace = tempDir.resolve("workspace");
        Path outside = tempDir.resolve("outside");
        Files.createDirectories(workspace);
        Files.createDirectories(outside);
        Files.writeString(outside.resolve("secret.txt"), "host-only-secret");
        Files.createSymbolicLink(workspace.resolve("linked-secret.txt"), outside.resolve("secret.txt"));

        ToolResult result = tool.execute(Workspace.unmanaged(workspace), List.of("host-only-secret", "."));

        assertThat(result.success()).isTrue();
        assertThat(result.output()).startsWith("No matches found");
    }

    @Test
    void skipsGitIgnoredFilesUnlessNoIgnoreIsGiven() throws IOException {
        Files.createDirectories(tempDir.resolve(".git"));
        Files.createDirectories(tempDir.resolve("node_modules/lib"));
        Files.writeString(tempDir.resolve(".gitignore"), "node_modules/\n");
        Files.writeString(tempDir.resolve("node_modules/lib/index.js"), "needle\n");
        Files.writeString(tempDir.resolve("App.js"), "needle\n");

        ToolResult search = tool.execute(Workspace.unmanaged(tempDir), List.of("needle"));
        ToolResult unrestricted = tool.execute(Workspace.unmanaged(tempDir), List.of("-u", "needle"));
        ToolResult longForm = tool.execute(Workspace.unmanaged(tempDir), List.of("--no-ignore", "--files"));

        assertThat(search.output()).isEqualTo("App.js\n1:needle");
        assertThat(unrestricted.output()).contains("App.js\n1:needle").contains("node_modules/lib/index.js\n1:needle");
        assertThat(longForm.output()).contains("node_modules/lib/index.js").doesNotContain(".git/");
    }

    @Test
    void aGlobCannotBringGitInternalsBack() throws IOException {
        Files.createDirectories(tempDir.resolve(".git"));
        Files.writeString(tempDir.resolve(".git/config"), "token=should-not-be-visible\n");

        ToolResult search = tool.execute(Workspace.unmanaged(tempDir),
                List.of("-u", "-g", ".git/**", "-g", "config", "should-not-be-visible"));
        ToolResult listing = tool.execute(Workspace.unmanaged(tempDir), List.of("--files", "-u", "-g", "**/config"));

        assertThat(search.output()).startsWith("No matches found");
        assertThat(listing.output()).isEqualTo("No files found.");
    }

    @Test
    void aPatternThatLooksLikeARipgrepFlagIsSearchedNotRun() throws IOException {
        Files.writeString(tempDir.resolve("build.sh"), "rg --pre=cat foo\n");

        ToolResult explicit = tool.execute(Workspace.unmanaged(tempDir), List.of("-e", "--pre=cat", "build.sh"));
        ToolResult afterDashes = tool.execute(Workspace.unmanaged(tempDir), List.of("--", "--pre=cat", "build.sh"));
        ToolResult asFlag = tool.execute(Workspace.unmanaged(tempDir), List.of("--pre=cat", "foo"));

        assertThat(explicit.output()).isEqualTo("build.sh\n1:rg --pre=cat foo");
        assertThat(afterDashes.output()).isEqualTo("build.sh\n1:rg --pre=cat foo");
        assertThat(asFlag.success()).isFalse();
        assertThat(asFlag.error()).startsWith("Unsupported option --pre.");
    }

    @Test
    void lookAroundAndBackreferencesUsePcre2() throws IOException {
        Files.writeString(tempDir.resolve("A.java"), "void handleBot() {}\nvoid handleUser() {}\nint aa = 1;\n");

        ToolResult lookahead = tool.execute(Workspace.unmanaged(tempDir), List.of("handle(?!Bot)\\w+", "A.java"));
        ToolResult backreference = tool.execute(Workspace.unmanaged(tempDir), List.of("(a)\\1", "A.java"));

        assertThat(lookahead.output()).isEqualTo("A.java\n2:void handleUser() {}");
        assertThat(backreference.output()).isEqualTo("A.java\n3:int aa = 1;");
    }

    @Test
    void aBacktrackingPronePatternStaysFast() throws IOException {
        // a polynomial blow-up for Java's backtracking regex: seconds on this one 29-character line
        Files.writeString(tempDir.resolve("trap.txt"), "a".repeat(28) + "!\n");

        ToolResult result = assertTimeoutPreemptively(Duration.ofSeconds(5),
                () -> tool.execute(Workspace.unmanaged(tempDir), List.of("(.*a){12}X", "trap.txt")));

        assertThat(result.output()).startsWith("No matches found");
    }

    @Test
    void theFileListCapNoteComesFirst() throws IOException {
        Files.createDirectories(tempDir.resolve("many"));
        for (int i = 0; i < 205; i++) {
            Files.writeString(tempDir.resolve("many/F" + String.format("%03d", i) + ".txt"), "x\n");
        }

        ToolResult listing = tool.execute(Workspace.unmanaged(tempDir), List.of("--files", "many"));

        assertThat(listing.output().lines().findFirst()).contains(SearchTool.FILES_CAPPED_NOTE);
        assertThat(listing.output().lines().skip(1)).hasSize(200).startsWith("many/F000.txt").endsWith("many/F199.txt");
    }

    @Test
    void timesOutInsteadOfBlockingTheAgent() throws IOException {
        AgentConfigProperties config = new AgentConfigProperties();
        config.getValidation().setToolTimeoutSeconds(0);
        SearchTool impatient = new SearchTool(new ToolCommandRunner(config));
        Files.writeString(tempDir.resolve("A.txt"), "needle\n");

        ToolResult result = impatient.execute(Workspace.unmanaged(tempDir), List.of("needle"));

        assertThat(result.success()).isFalse();
        assertThat(result.error()).startsWith("Search timed out");
    }

    @Test
    void nativeMatchFlagsWork() throws IOException {
        Files.writeString(tempDir.resolve("A.java"), "int count = 0;\nint counter = 1;\nCOUNT\ncount\n");

        ToolResult word = tool.execute(Workspace.unmanaged(tempDir), List.of("-w", "count", "A.java"));
        ToolResult invert = tool.execute(Workspace.unmanaged(tempDir), List.of("-v", "count", "A.java"));
        ToolResult line = tool.execute(Workspace.unmanaged(tempDir), List.of("-x", "count", "A.java"));
        ToolResult smart = tool.execute(Workspace.unmanaged(tempDir), List.of("-S", "COUNT", "A.java"));
        ToolResult lastCaseFlagWins = tool.execute(Workspace.unmanaged(tempDir), List.of("-i", "-s", "COUNT", "A.java"));
        ToolResult pcre2 = tool.execute(Workspace.unmanaged(tempDir), List.of("-P", "count(?= =)", "A.java"));

        assertThat(word.output()).isEqualTo("A.java\n1:int count = 0;\n4:count");
        assertThat(invert.output()).isEqualTo("A.java\n3:COUNT");
        assertThat(line.output()).isEqualTo("A.java\n4:count");
        assertThat(smart.output()).isEqualTo("A.java\n3:COUNT");
        assertThat(lastCaseFlagWins.output()).isEqualTo("A.java\n3:COUNT");
        assertThat(pcre2.output()).isEqualTo("A.java\n1:int count = 0;");
    }

    @Test
    void countsAndFileTypes() throws IOException {
        Files.createDirectories(tempDir.resolve("src"));
        Files.writeString(tempDir.resolve("src/A.java"), "needle\nneedle\n");
        Files.writeString(tempDir.resolve("src/b.js"), "needle\n");

        ToolResult count = tool.execute(Workspace.unmanaged(tempDir), List.of("-c", "needle"));
        ToolResult javaOnly = tool.execute(Workspace.unmanaged(tempDir), List.of("-t", "java", "needle"));
        ToolResult notJs = tool.execute(Workspace.unmanaged(tempDir), List.of("-T", "js", "-l", "needle"));
        ToolResult unknownType = tool.execute(Workspace.unmanaged(tempDir), List.of("-t", "nosuchtype", "needle"));

        assertThat(count.output()).isEqualTo("src/A.java:2\nsrc/b.js:1");
        assertThat(javaOnly.output()).isEqualTo("src/A.java\n1:needle\n2:needle");
        assertThat(notJs.output()).isEqualTo("src/A.java");
        assertThat(unknownType.success()).isFalse();
        assertThat(unknownType.error()).startsWith("Search failed:").contains("nosuchtype");
    }

    @Test
    void resultsAreInPathOrderWhateverOrderRipgrepFindsThem() throws IOException {
        for (int dir = 0; dir < 20; dir++) {
            Files.createDirectories(tempDir.resolve("d" + dir));
            for (int f = 0; f < 20; f++) {
                Files.writeString(tempDir.resolve("d" + dir + "/F" + f + ".txt"), "needle\n");
            }
        }

        List<String> first = tool.execute(Workspace.unmanaged(tempDir), List.of("needle")).output().lines().toList();
        List<String> second = tool.execute(Workspace.unmanaged(tempDir), List.of("needle")).output().lines().toList();

        assertThat(first).first().isEqualTo(SearchTool.SEARCH_CAPPED_NOTE);
        List<String> headings = first.stream().filter(l -> l.endsWith(".txt")).toList();
        assertThat(headings).hasSize(SearchTool.MAX_SEARCH_MATCHES).isSorted();
        assertThat(first).filteredOn(l -> l.equals("1:needle")).hasSize(SearchTool.MAX_SEARCH_MATCHES);
        assertThat(second).isEqualTo(first);
    }

    @Test
    void theResultCapCutsCleanlyAcrossFilesWithContext() throws IOException {
        // 41 files x 5 hits = 205 matches; the 201st is in F40.txt, which must not show
        for (int f = 0; f < 41; f++) {
            Files.writeString(tempDir.resolve("F" + String.format("%02d", f) + ".txt"),
                    "ctx\nhit\n".repeat(SearchTool.MAX_SEARCH_MATCHES_PER_FILE));
        }

        ToolResult result = tool.execute(Workspace.unmanaged(tempDir), List.of("-B", "1", "hit"));

        List<String> lines = result.output().lines().toList();
        assertThat(lines.getFirst()).isEqualTo(SearchTool.SEARCH_CAPPED_NOTE);
        assertThat(lines.stream().filter(l -> l.matches("\\d+:hit"))).hasSize(SearchTool.MAX_SEARCH_MATCHES);
        assertThat(lines).noneMatch(l -> l.startsWith("F40.txt"));
        assertThat(lines.getLast()).isEqualTo("10:hit");
        assertThat(result.output()).contains("F00.txt\n1-ctx\n2:hit\n").contains("10:hit\n\nF01.txt\n1-ctx\n");
    }

    @Test
    void longLinesAreCutToAPreview() throws IOException {
        Files.writeString(tempDir.resolve("bundle.min.js"), "x".repeat(5_000) + " needle\n");

        ToolResult result = tool.execute(Workspace.unmanaged(tempDir), List.of("needle"));

        assertThat(result.output()).startsWith("bundle.min.js\n1:xxx").contains("omitted")
                .hasSizeLessThan(Ripgrep.MAX_COLUMNS + 100);
    }

    @Test
    void aFileCutAtThePerFileLimitShowsNoContextOfTheMatchLeftOut() throws IOException {
        Files.createDirectories(tempDir.resolve("src"));
        // matches next to each other: the line after the 5th is the 6th match, not context to show
        Files.writeString(tempDir.resolve("src/Adjacent.txt"), "hit\n".repeat(7));
        // matches far apart: the 6th match's group, and the -- before it, are left out
        Files.writeString(tempDir.resolve("src/Apart.txt"), "hit\nctx\nfar\nfar\n".repeat(7));

        ToolResult adjacent = tool.execute(Workspace.unmanaged(tempDir), List.of("-A", "1", "hit", "src", "-g", "Adjacent.txt"));
        ToolResult apart = tool.execute(Workspace.unmanaged(tempDir), List.of("-C", "1", "hit", "src", "-g", "Apart.txt"));

        assertThat(adjacent.output()).isEqualTo("""
                src/Adjacent.txt (showing 5 of 5+)
                1:hit
                2:hit
                3:hit
                4:hit
                5:hit

                5 matches in 1 file; 1 file cut at 5 matches per file, pass -m N to see more.""");
        assertThat(apart.output()).startsWith("src/Apart.txt (showing 5 of 5+)\n1:hit\n2-ctx\n--\n4-far\n5:hit\n")
                .contains("\n16-far\n17:hit\n18-ctx\n\n5 matches in 1 file;")
                .doesNotContain("20-far").doesNotContain("21:hit");
    }
}
