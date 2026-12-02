package org.remus.giteabot.agent.tools.builtin.context;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.remus.giteabot.agent.tools.builtin.ToolCommandRunner;
import org.remus.giteabot.agent.validation.PathRejectedException;
import org.remus.giteabot.agent.validation.Workspace;
import org.remus.giteabot.agent.validation.model.ToolResult;
import org.remus.giteabot.config.AgentConfigProperties;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Focused tests of {@link CtagsDepsTool}: the formatting of ctags output and the argument checks. */
class CtagsDepsToolTest {

    private final CtagsDepsTool tool = new CtagsDepsTool(new ToolCommandRunner(new AgentConfigProperties()));

    @TempDir
    Path tempDir;

    @Test
    void formatCtagsDependencies_javaImportsAndPackage() {
        // Real ctags output with --extras=+r:
        // - package declaration: kind=package, no extras=reference
        // - import statements:   kind=package, extras=reference
        String ctagsJson = """
                {"_type":"tag", "name":"org.remus.giteabot.admin", "path":"/tmp/BotService.java", "kind":"package", "line": 1}
                {"_type":"tag", "name":"java.util.List", "path":"/tmp/BotService.java", "kind":"package", "extras":"reference", "line": 3}
                {"_type":"tag", "name":"org.remus.giteabot.admin.entity.Bot", "path":"/tmp/BotService.java", "kind":"package", "extras":"reference", "line": 4}
                {"_type":"tag", "name":"lombok.RequiredArgsConstructor", "path":"/tmp/BotService.java", "kind":"package", "extras":"reference", "line": 5}
                """;

        String result = CtagsDepsTool.formatCtagsDependencies("BotService.java", ctagsJson);

        assertThat(result).isEqualTo("{\"file\":\"BotService.java\","
                + "\"declared_namespace_or_package\":\"org.remus.giteabot.admin\","
                + "\"dependencies\":[\"java.util.List\",\"org.remus.giteabot.admin.entity.Bot\",\"lombok.RequiredArgsConstructor\"]}");
    }

    @Test
    void formatCtagsDependencies_noImports() {
        String ctagsJson = """
                {"_type":"tag", "name":"org.example", "path":"/tmp/Simple.java", "kind":"package", "line": 1}
                """;

        String result = CtagsDepsTool.formatCtagsDependencies("Simple.java", ctagsJson);

        assertThat(result).isEqualTo(
                "{\"file\":\"Simple.java\",\"declared_namespace_or_package\":\"org.example\",\"dependencies\":[]}");
    }

    @Test
    void formatCtagsDependencies_noNamespace() {
        // TypeScript/JavaScript imports tagged by ctags (with --extras=+r)
        // typically get kind=package and extras=reference.
        String ctagsJson = """
                {"_type":"tag", "name":"react", "path":"/tmp/App.tsx", "kind":"package", "extras":"reference", "line": 1}
                {"_type":"tag", "name":"./useAuth", "path":"/tmp/App.tsx", "kind":"package", "extras":"reference", "line": 2}
                """;

        String result = CtagsDepsTool.formatCtagsDependencies("App.tsx", ctagsJson);

        assertThat(result).isEqualTo("{\"file\":\"App.tsx\",\"declared_namespace_or_package\":\"none\","
                + "\"dependencies\":[\"react\",\"./useAuth\"]}");
    }

    @Test
    void formatCtagsDependencies_escapesSpecialCharactersRoundTrip() {
        // A name with a backslash, a quote and a control character: ctags escapes them,
        // the reader must unescape them and the output must escape them again.
        String ctagsJson = """
                {"_type":"tag", "name":"dir\\\\sub\\"q\\u0001.h", "kind":"header", "extras":"reference"}
                """;

        String result = CtagsDepsTool.formatCtagsDependencies("x.c", ctagsJson);

        assertThat(result).isEqualTo("{\"file\":\"x.c\",\"declared_namespace_or_package\":\"none\","
                + "\"dependencies\":[\"dir\\\\sub\\\"q\\u0001.h\"]}");
        assertThat(CtagsJson.parse(result).get("dependencies").get(0).asString())
                .isEqualTo("dir\\sub\"q\u0001.h");
    }

    @ParameterizedTest
    @NullAndEmptySource
    void formatCtagsDependencies_noOutput(String ctagsJson) {
        String result = CtagsDepsTool.formatCtagsDependencies("Empty.java", ctagsJson);

        assertThat(result).isEqualTo(
                "{\"file\":\"Empty.java\",\"declared_namespace_or_package\":\"none\",\"dependencies\":[]}");
    }

    @Test
    void missingArgs_returnsFailure() throws Exception {
        ToolResult result = tool.execute(Workspace.unmanaged(tempDir), List.of());

        assertThat(result.success()).isFalse();
        assertThat(result.error()).contains("requires a file path");
    }

    @Test
    void fileNotFound_returnsFailure() throws Exception {
        ToolResult result = tool.execute(Workspace.unmanaged(tempDir), List.of("nonexistent.tsx"));

        assertThat(result.success()).isFalse();
        assertThat(result.error()).contains("File not found");
    }

    @Test
    void pathTraversal_isRejected() {
        assertThatThrownBy(() -> tool.execute(Workspace.unmanaged(tempDir), List.of("../etc/shadow")))
                .isInstanceOf(PathRejectedException.class)
                .hasMessageContaining("escapes");
    }

    @Test
    void formattedResultRetainsTheCaptureTruncationWarning() throws Exception {
        Assumptions.assumeTrue(CtagsAvailability.jsonCtagsAvailable(), "Universal Ctags with JSON support is not installed");
        StringBuilder source = new StringBuilder();
        for (int i = 0; i < 200; i++) {
            source.append("import aaa.pkg.Dependency").append(i).append(";\n");
        }
        source.append("public class Many {\n");
        for (int i = 0; i < 200; i++) {
            source.append("public void method").append(i).append("() {}\n");
        }
        source.append("}\n");
        Files.writeString(tempDir.resolve("Many.java"), source);

        ToolResult result = tool.execute(Workspace.unmanaged(tempDir), List.of("Many.java", "500"));

        assertThat(result.success()).isTrue();
        assertThat(result.output()).contains("Dependency");
        assertThat(result.outputTruncated()).isTrue();
        assertThat(result.formatForAi()).contains("not complete evidence");
    }

    @Test
    void completeResultHasNoTruncationWarning() throws Exception {
        Assumptions.assumeTrue(CtagsAvailability.jsonCtagsAvailable(), "Universal Ctags with JSON support is not installed");
        Files.writeString(tempDir.resolve("Small.java"), "import java.util.List;\npublic class Small {}\n");

        ToolResult result = tool.execute(Workspace.unmanaged(tempDir), List.of("Small.java"));

        assertThat(result.success()).isTrue();
        assertThat(result.outputTruncated()).isFalse();
        assertThat(result.formatForAi()).doesNotContain("not complete evidence");
    }
}
