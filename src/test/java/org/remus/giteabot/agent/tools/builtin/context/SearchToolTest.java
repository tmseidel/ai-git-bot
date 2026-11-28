package org.remus.giteabot.agent.tools.builtin.context;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.remus.giteabot.agent.validation.PathRejectedException;
import org.remus.giteabot.agent.validation.ToolResult;
import org.remus.giteabot.agent.validation.Workspace;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Focused tests of {@link SearchTool}. */
class SearchToolTest {

    private final SearchTool tool = new SearchTool();

    @TempDir
    Path tempDir;

    private Logger toolLogger;
    private ListAppender<ILoggingEvent> logEvents;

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
        assertThat(result.output()).contains("src/Config.java:2:     private ConfigService service;");
    }

    @Test
    void supportsEscapedAlternationFromAiGeneratedPatterns() throws IOException {
        Path file = tempDir.resolve("src/GiteaWebhookHandler.java");
        Files.createDirectories(file.getParent());
        Files.writeString(file, """
                class GiteaWebhookHandler {
                    void handleBotCommand() {}
                    void handleInlineComment() {}
                }
                """);

        ToolResult result = tool.execute(Workspace.unmanaged(tempDir), List.of("handleBotCommand\\|handleInlineComment", "src", "-n"));

        assertThat(result.success()).isTrue();
        assertThat(result.output()).contains("src/GiteaWebhookHandler.java:2:     void handleBotCommand() {}");
        assertThat(result.output()).contains("src/GiteaWebhookHandler.java:3:     void handleInlineComment() {}");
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
        assertThat(result.output()).contains("src/ReviewNotes.java:2:     String value = \"Clarifying question\";");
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
        assertThat(flagFirst.output()).contains("src/OrderExporter.java:1:");
        assertThat(alternation.output()).contains("src/OrderExporter.java:1:").contains("src/Discount.java:1:");
        assertThat(withContext.output()).contains("src/Discount.java:1:").doesNotContain("OrderExporter");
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

        assertThat(arrow.output()).contains("src/Notes.md:1:");
        assertThat(explicit.output()).contains("src/Notes.md:2:");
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

        assertThat(both.output()).contains("A.txt:1: foo here").contains("A.txt:2: bar there").doesNotContain("baz");
        assertThat(pathFirst.output()).contains("B.txt:1: foo").doesNotContain("A.txt");
        assertThat(longForm.output()).contains("B.txt:1: foo").doesNotContain("A.txt");
        assertThat(fixed.output()).contains("Lit.txt:1: a.b").contains("Lit.txt:3: c+d")
                .doesNotContain("Lit.txt:2:").doesNotContain("Lit.txt:4:");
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
                .contains("src/Config.java:1: void reviewPullRequest(A a) {}");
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
    void capsMatchesPerFileUnlessOneFileIsSearched() throws IOException {
        Files.createDirectories(tempDir.resolve("src"));
        Files.writeString(tempDir.resolve("src/Snapshot.pcf"), "prune: true\n".repeat(12));
        Files.writeString(tempDir.resolve("src/App.pkl"), "prune = true\n");

        ToolResult wide = tool.execute(Workspace.unmanaged(tempDir), List.of("prune", "src"));
        ToolResult oneFile = tool.execute(Workspace.unmanaged(tempDir), List.of("prune", "src/Snapshot.pcf"));
        ToolResult filesOnly = tool.execute(Workspace.unmanaged(tempDir), List.of("-l", "prune", "src"));

        int perFile = SearchTool.MAX_SEARCH_MATCHES_PER_FILE;
        assertThat(wide.output().lines().filter(l -> l.startsWith("src/Snapshot.pcf:"))).hasSize(perFile + 1);
        assertThat(wide.output()).contains("src/Snapshot.pcf:" + perFile + ": prune: true")
                .doesNotContain("src/Snapshot.pcf:" + (perFile + 1) + ":")
                .contains("src/Snapshot.pcf: … " + (12 - perFile) + " more matches in this file; "
                        + "search that file alone to see all.")
                .contains("src/App.pkl:1: prune = true");
        assertThat(oneFile.output().lines()).hasSize(12);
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
        assertThat(capped.output().lines().filter(l -> l.startsWith("src/Big.txt:"))).hasSize(200);
        assertThat(complete.output()).doesNotContain(SearchTool.SEARCH_CAPPED_NOTE);
    }

    @Test
    void doesNotSayCappedForExactlyAsManyMatchesAsTheCap() throws IOException {
        Files.createDirectories(tempDir.resolve("src"));
        Files.writeString(tempDir.resolve("src/Exact.txt"), "needle\n".repeat(200));
        Files.writeString(tempDir.resolve("src/One.txt"), "needle\n".repeat(201));

        ToolResult exact = tool.execute(Workspace.unmanaged(tempDir), List.of("needle", "src/Exact.txt"));
        ToolResult over = tool.execute(Workspace.unmanaged(tempDir), List.of("needle", "src/One.txt"));

        assertThat(exact.output().lines().filter(l -> l.contains("Exact.txt:"))).hasSize(200);
        assertThat(exact.output()).doesNotContain(SearchTool.SEARCH_CAPPED_NOTE);
        assertThat(over.output()).startsWith(SearchTool.SEARCH_CAPPED_NOTE);
    }

    @Test
    void usesSingularForOneRemainingMatch() throws IOException {
        int perFile = SearchTool.MAX_SEARCH_MATCHES_PER_FILE;
        Files.createDirectories(tempDir.resolve("src"));
        Files.writeString(tempDir.resolve("src/Snapshot.pcf"), "prune: true\n".repeat(perFile + 1));
        Files.writeString(tempDir.resolve("src/App.pkl"), "prune = true\n");

        ToolResult result = tool.execute(Workspace.unmanaged(tempDir), List.of("prune", "src"));

        assertThat(result.output()).contains("src/Snapshot.pcf: … 1 more match in this file; "
                + "search that file alone to see all.");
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

        assertThat(all.output()).contains("doc/AGENT.md:1: use rg here", "doc/TOOLS.md:1: rg and find")
                .doesNotContain("Not searched");
        assertThat(secondPattern.success()).isTrue();
        assertThat(secondPattern.output()).startsWith("Not searched, path not found: find|grep")
                .contains("doc/AGENT.md:1:");
        assertThat(noneExists.success()).isFalse();
        assertThat(noneExists.error()).isEqualTo("Path not found: gone, missing");
        assertThat(overlapping.output()).isEqualTo("doc/TOOLS.md:1: rg and find");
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

        assertThat(shallow.output()).contains("Top.txt:1:").doesNotContain("Low.txt");
        assertThat(deep.output()).contains("Top.txt:1:").contains("sub/deep/Low.txt:1:");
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
                "A.txt:3: hit3", "A.txt-4- l4", "--", "A.txt:8: hit8", "A.txt-9- l9");
        // overlapping windows merge into one group without a separator
        assertThat(around.output().lines()).containsExactly(
                "A.txt-1- l1", "A.txt-2- l2", "A.txt:3: hit3", "A.txt-4- l4", "A.txt-5- l5",
                "A.txt-6- l6", "A.txt-7- l7", "A.txt:8: hit8", "A.txt-9- l9");
        assertThat(longForm.output().lines()).containsExactly("A.txt-2- l2", "A.txt:3: hit3");
        assertThat(twoFiles.output().lines()).containsExactly(
                "A.txt-2- l2", "A.txt:3: hit3", "--", "B.txt:1: hit1");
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

        assertThat(mixed.output().lines()).containsExactly("A.txt-14- l14", "A.txt:15: hit");
        int max = SearchRequest.MAX_SEARCH_CONTEXT_LINES;
        assertThat(huge.output().lines()).hasSize(2 * max + 1)
                .startsWith("A.txt-" + (15 - max) + "- l" + (15 - max));
    }

    @Test
    void anArgumentErrorIsAFailedResultCarryingTheMessage() throws IOException {
        Files.writeString(tempDir.resolve("A.txt"), "foo\n");

        ToolResult result = tool.execute(Workspace.unmanaged(tempDir), List.of("-v", "foo"));

        assertThat(result.success()).isFalse();
        assertThat(result.error()).startsWith("Unsupported flag -v.").contains(SearchRequest.SEARCH_SUPPORTED_FLAGS);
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
                list.html:1: ${entry.model
                list.html:1: ${entry.tokens
                list.html:3: ${entry.cost""");
        assertThat(longForm.output()).isEqualTo("list.html:3: entry.cost");
        // as in ripgrep, context lines stay whole
        assertThat(withContext.output()).isEqualTo("list.html-2- <p>static text</p>\nlist.html:3: entry.cost");
        // a pattern that matches only the empty string prints nothing for that line
        assertThat(emptyMatches.output()).doesNotContain("list.html:");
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

        assertThat(search.output()).isEqualTo("src/main/Router.java:1: pr-diff");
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
        assertThat(result.output()).contains("src/Index.cshtml:1: ");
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
        assertThat(result.output()).contains("src/Index.cshtml:1: ");
        assertThat(result.output()).contains("src/legacy.txt:1: ");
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
                .contains("A.txt:1: needle");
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
}
