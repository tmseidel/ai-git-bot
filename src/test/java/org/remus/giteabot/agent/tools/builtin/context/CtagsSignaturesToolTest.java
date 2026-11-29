package org.remus.giteabot.agent.tools.builtin.context;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.remus.giteabot.agent.tools.builtin.ToolCommandRunner;
import org.remus.giteabot.agent.validation.PathRejectedException;
import org.remus.giteabot.agent.validation.ToolResult;
import org.remus.giteabot.agent.validation.Workspace;
import org.remus.giteabot.config.AgentConfigProperties;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Focused tests of {@link CtagsSignaturesTool}: the formatting of ctags output and the argument checks. */
class CtagsSignaturesToolTest {

    private final CtagsSignaturesTool tool = new CtagsSignaturesTool(new ToolCommandRunner(new AgentConfigProperties()));

    @TempDir
    Path tempDir;

    @Test
    void formatCtagsSignatures_javaClassWithMethods() {
        String ctagsJson = """
                {"_type":"tag", "name":"OrderProcessor", "path":"/tmp/OrderProcessor.java", "pattern":"/^public class OrderProcessor {$/", "line": 5, "kind":"class", "end": 15}
                {"_type":"tag", "name":"OrderProcessor", "path":"/tmp/OrderProcessor.java", "pattern":"/^    public OrderProcessor(String id) {$/", "line": 6, "kind":"method", "scope":"OrderProcessor", "scopeKind":"class", "end": 6}
                {"_type":"tag", "name":"process", "path":"/tmp/OrderProcessor.java", "pattern":"/^    public void process() {$/", "line": 8, "kind":"method", "scope":"OrderProcessor", "scopeKind":"class", "end": 8}
                {"_type":"tag", "name":"cleanup", "path":"/tmp/OrderProcessor.java", "pattern":"/^    private void cleanup() {$/", "line": 10, "kind":"method", "scope":"OrderProcessor", "scopeKind":"class", "end": 10}
                """;

        String result = CtagsSignaturesTool.formatCtagsSignatures("src/main/java/com/example/OrderProcessor.java", ctagsJson, 100);

        assertThat(result).contains("### OrderProcessor.java");
        assertThat(result).contains("```java");
        assertThat(result).contains("class OrderProcessor");
        assertThat(result).contains("constructor OrderProcessor");
        assertThat(result).contains("  method process()");
        assertThat(result).contains("  method cleanup()");
        assertThat(result).contains("```");
    }

    @Test
    void formatCtagsSignatures_ctags6xConstructorKind() {
        // ctags 6.x emits a distinct "constructor" kind
        String ctagsJson = """
                {"_type":"tag", "name":"MyService", "path":"/tmp/MyService.java", "kind":"class", "line": 3, "end": 12}
                {"_type":"tag", "name":"MyService", "path":"/tmp/MyService.java", "kind":"constructor", "signature":"(String name, int port)", "scope":"MyService", "scopeKind":"class", "line": 5}
                """;

        String result = CtagsSignaturesTool.formatCtagsSignatures("MyService.java", ctagsJson, 100);

        assertThat(result).contains("constructor MyService(String name, int port)");
    }

    @Test
    void formatCtagsSignatures_interfaceWithMethod() {
        String ctagsJson = """
                {"_type":"tag", "name":"Repository", "path":"/tmp/Repository.java", "kind":"interface", "line": 1}
                {"_type":"tag", "name":"findById", "path":"/tmp/Repository.java", "kind":"method", "signature":"(Long id)", "scope":"Repository", "scopeKind":"interface", "line": 3}
                """;

        String result = CtagsSignaturesTool.formatCtagsSignatures("Repository.java", ctagsJson, 100);

        assertThat(result).contains("interface Repository");
        assertThat(result).contains("  method findById(Long id)");
    }

    @Test
    void formatCtagsSignatures_pythonClass() {
        String ctagsJson = """
                {"_type":"tag", "name":"OrderProcessor", "path":"/tmp/order_processor.py", "kind":"class", "line": 1}
                {"_type":"tag", "name":"__init__", "path":"/tmp/order_processor.py", "kind":"member", "scope":"OrderProcessor", "scopeKind":"class", "line": 3}
                {"_type":"tag", "name":"process_order", "path":"/tmp/order_processor.py", "kind":"member", "scope":"OrderProcessor", "scopeKind":"class", "line": 6}
                """;

        String result = CtagsSignaturesTool.formatCtagsSignatures("order_processor.py", ctagsJson, 100);

        assertThat(result).contains("### order_processor.py");
        assertThat(result).contains("```python");
        assertThat(result).contains("class OrderProcessor");
        assertThat(result).contains("  method __init__");
        assertThat(result).contains("  method process_order");
    }

    @Test
    void formatCtagsSignatures_typescriptFunction() {
        String ctagsJson = """
                {"_type":"tag", "name":"LoginForm", "path":"/tmp/LoginForm.tsx", "kind":"function", "line": 4}
                """;

        String result = CtagsSignaturesTool.formatCtagsSignatures("components/LoginForm.tsx", ctagsJson, 100);

        assertThat(result).contains("```typescript");
        assertThat(result).contains("function LoginForm()");
    }

    @Test
    void formatCtagsSignatures_limitTruncatesOutput() {
        String ctagsJson = """
                {"_type":"tag", "name":"A", "path":"/tmp/Many.java", "kind":"class", "line": 1}
                {"_type":"tag", "name":"m1", "path":"/tmp/Many.java", "kind":"method", "scope":"A", "scopeKind":"class", "line": 2}
                {"_type":"tag", "name":"m2", "path":"/tmp/Many.java", "kind":"method", "scope":"A", "scopeKind":"class", "line": 3}
                {"_type":"tag", "name":"m3", "path":"/tmp/Many.java", "kind":"method", "scope":"A", "scopeKind":"class", "line": 4}
                """;

        String result = CtagsSignaturesTool.formatCtagsSignatures("Many.java", ctagsJson, 2);

        assertThat(result).contains("more signature(s) omitted");
    }

    @Test
    void formatCtagsSignatures_emptyOutputReturnsPlaceholder() {
        String result = CtagsSignaturesTool.formatCtagsSignatures("Empty.java", "", 100);

        assertThat(result).contains("No classes or methods detected");
    }

    @Test
    void formatCtagsSignatures_nullOutputReturnsPlaceholder() {
        String result = CtagsSignaturesTool.formatCtagsSignatures("NullFile.java", null, 100);

        assertThat(result).contains("No classes or methods detected");
    }

    @Test
    void formatCtagsSignatures_skipsVariablesAndUnknownKinds() {
        String ctagsJson = """
                {"_type":"tag", "name":"MyClass", "path":"/tmp/MyClass.java", "kind":"class", "line": 1}
                {"_type":"tag", "name":"counter", "path":"/tmp/MyClass.java", "kind":"field", "scope":"MyClass", "scopeKind":"class", "line": 3}
                {"_type":"tag", "name":"doWork", "path":"/tmp/MyClass.java", "kind":"method", "scope":"MyClass", "scopeKind":"class", "line": 5}
                """;

        String result = CtagsSignaturesTool.formatCtagsSignatures("MyClass.java", ctagsJson, 100);

        assertThat(result).contains("class MyClass");
        assertThat(result).contains("method doWork()");
        assertThat(result).doesNotContain("counter");  // variables are skipped
    }

    @Test
    void missingArgs_returnsFailure() throws Exception {
        ToolResult result = tool.execute(Workspace.unmanaged(tempDir), List.of());

        assertThat(result.success()).isFalse();
        assertThat(result.error()).contains("requires a file path");
    }

    @Test
    void fileNotFound_returnsFailure() throws Exception {
        ToolResult result = tool.execute(Workspace.unmanaged(tempDir), List.of("nonexistent.java"));

        assertThat(result.success()).isFalse();
        assertThat(result.error()).contains("File not found");
    }

    @Test
    void pathTraversal_isRejected() {
        assertThatThrownBy(() -> tool.execute(Workspace.unmanaged(tempDir), List.of("../../etc/passwd")))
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
        assertThat(result.output()).contains("class Many");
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
