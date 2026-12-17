package org.remus.giteabot.agent.tools;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EmptySource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.remus.giteabot.agent.tools.model.ToolDisplayBucket;
import org.remus.giteabot.agent.tools.model.ToolKind;
import org.remus.giteabot.agent.tools.model.ToolRole;
import org.remus.giteabot.ai.model.ToolDescriptor;
import org.remus.giteabot.config.AgentConfigProperties;
import org.remus.giteabot.mcp.McpToolCatalog;
import org.remus.giteabot.mcp.McpToolDefinition;
import tools.jackson.databind.JsonNode;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

class ToolCatalogTest {

    private ToolCatalog catalog;

    @BeforeEach
    void setUp() {
        catalog = new ToolCatalog(new AgentConfigProperties());
    }

    @Test
    void contextToolsAreClassifiedAsContext() {
        for (String name : catalog.contextToolNames()) {
            assertThat(catalog.kindOf(name)).as(name).isEqualTo(ToolKind.CONTEXT);
            assertThat(catalog.isContext(name)).isTrue();
            assertThat(catalog.isFile(name)).isFalse();
            assertThat(catalog.isValidation(name)).isFalse();
            assertThat(catalog.isSilent(name)).isTrue();
        }
    }

    @Test
    void prFindingLookupIsAvailableOnlyToTheCodingAgent() {
        assertThat(catalog.kindOf("get-pr-finding")).isEqualTo(ToolKind.CONTEXT);
        assertThat(catalog.describeFor(ToolRole.CODING, "get-pr-finding")).isPresent();
        assertThat(catalog.describeFor(ToolRole.WRITER, "get-pr-finding")).isEmpty();
        assertThat(catalog.nativeDescriptors(ToolRole.CODING, McpToolCatalog.empty(), null))
                .extracting(ToolDescriptor::name).contains("get-pr-finding");
        assertThat(catalog.nativeDescriptors(ToolRole.WRITER, McpToolCatalog.empty(), null))
                .extracting(ToolDescriptor::name).doesNotContain("get-pr-finding");
    }

    @Test
    void fileToolsAreClassifiedAsFile() {
        for (String name : catalog.fileToolNames()) {
            assertThat(catalog.kindOf(name)).as(name).isEqualTo(ToolKind.FILE);
            assertThat(catalog.isFile(name)).isTrue();
            assertThat(catalog.isSilent(name)).isTrue();
        }
    }

    @Test
    void validationToolsAreClassifiedAsValidation() {
        // mvn / gradle / npm / dotnet etc. come from AgentConfigProperties defaults
        assertThat(catalog.kindOf("mvn")).isEqualTo(ToolKind.VALIDATION);
        assertThat(catalog.isValidation("mvn")).isTrue();
        assertThat(catalog.isSilent("mvn")).isFalse();

        // Moon is a configured binary validator, not a bespoke native tool.
        assertThat(catalog.kindOf("moon")).isEqualTo(ToolKind.VALIDATION);
        assertThat(catalog.validationToolNames()).contains("moon");
        assertThat(catalog.describeFor(ToolRole.CODING, "moon"))
                .hasValue("Run Moon CI in a Moon workspace (e.g. ci --base HEAD :build).");
        assertThat(catalog.usageHint("moon"))
                .hasValueSatisfying(hint -> assertThat(hint).contains("moon ci --base HEAD [targets]"));
    }

    @Test
    void executeIsAValidationTool() {
        // `execute` is the repository-script validation tool: classification only,
        // its argument handling lives in ToolExecutionService.
        assertThat(catalog.validationToolNames()).contains("execute");
        assertThat(catalog.kindOf("execute")).isEqualTo(ToolKind.VALIDATION);
        assertThat(catalog.isValidation("execute")).isTrue();
        assertThat(catalog.isSilent("execute")).isFalse();
        assertThat(catalog.bucketOf("execute")).isEqualTo(ToolDisplayBucket.VALIDATION);
    }

    @Test
    void mcpPrefixedToolIsMcpKind() {
        assertThat(catalog.kindOf("mcp:github:list_issues")).isEqualTo(ToolKind.MCP);
        assertThat(catalog.isMcp("mcp:github:list_issues")).isTrue();
        assertThat(catalog.isSilent("mcp:github:list_issues")).isTrue();
    }

    @Test
    void writerRepositoryToolsAreClassifiedAsRepository() {
        assertThat(catalog.kindOf("get-issue")).isEqualTo(ToolKind.REPOSITORY);
        assertThat(catalog.kindOf("search-issues")).isEqualTo(ToolKind.REPOSITORY);
        assertThat(catalog.isSilent("get-issue")).isTrue();
    }

    @Test
    void unknownToolIsUnknown() {
        assertThat(catalog.kindOf("does-not-exist")).isEqualTo(ToolKind.UNKNOWN);
        assertThat(catalog.kindOf(null)).isEqualTo(ToolKind.UNKNOWN);
        assertThat(catalog.kindOf("  ")).isEqualTo(ToolKind.UNKNOWN);
        // Important: unknown is NOT silent (we want to surface it, e.g. as "Will run").
        assertThat(catalog.isSilent("does-not-exist")).isFalse();
    }

    @Test
    void bucketOfMapsCorrectly() {
        assertThat(catalog.bucketOf("cat")).isEqualTo(ToolDisplayBucket.CONTEXT);
        assertThat(catalog.bucketOf("mcp:github:list_issues")).isEqualTo(ToolDisplayBucket.CONTEXT);
        assertThat(catalog.bucketOf("get-issue")).isEqualTo(ToolDisplayBucket.CONTEXT);
        assertThat(catalog.bucketOf("write-file")).isEqualTo(ToolDisplayBucket.MUTATION);
        assertThat(catalog.bucketOf("patch-file")).isEqualTo(ToolDisplayBucket.MUTATION);
        assertThat(catalog.bucketOf("mvn")).isEqualTo(ToolDisplayBucket.VALIDATION);
        assertThat(catalog.bucketOf("does-not-exist")).isEqualTo(ToolDisplayBucket.VALIDATION);
    }

    @Test
    void normalizesCaseAndWhitespace() {
        assertThat(catalog.kindOf(" WRITE-FILE ")).isEqualTo(ToolKind.FILE);
        assertThat(catalog.kindOf("CAT")).isEqualTo(ToolKind.CONTEXT);
    }

    // ---------- Native-descriptor surface (moved here from the deleted AgentNativeToolsTest) ----------

    @ParameterizedTest
    @ValueSource(strings = {"rg", "find", "cat", "git-log", "git-blame", "tree",
            "ctags-signatures", "ctags-deps", "pr-diff", "get-issue", "search-issues", "execute-code"})
    void readOnlyReviewToolsAreAvailableAcrossCatalogSurfaces(String name) {
        assertThat(catalog.describeFor(ToolRole.REVIEW, name)).isPresent();
        assertThat(catalog.reviewToolNames(Set.of(name))).containsExactly(name);
        assertThat(catalog.nativeDescriptors(ToolRole.REVIEW, McpToolCatalog.empty(), Set.of(name)))
                .extracting(ToolDescriptor::name).containsExactly(name);
    }

    @ParameterizedTest
    @ValueSource(strings = {"branch-switcher", "write-file", "patch-file", "mkdir", "delete-file",
            "mvn", "npm", "yarn", "python3", "pr-test-write", "pr-test-run", "unit-test-write", "doc-write",
            "doc-delete", "i18n-write", "i18n-delete", "grep", "ripgrep", "does-not-exist"})
    void nonReviewToolsStayUnavailableEvenWhenConfigured(String name) {
        assertThat(catalog.describeFor(ToolRole.REVIEW, name)).isEmpty();
        assertThat(catalog.reviewToolNames(Set.of(name))).isEmpty();
        assertThat(catalog.nativeDescriptors(ToolRole.REVIEW, McpToolCatalog.empty(), Set.of(name)))
                .isEmpty();
    }

    @ParameterizedTest
    @NullSource
    @EmptySource
    void reviewWithoutBuiltinSelectionAdvertisesOnlySelectedMcpTools(Set<String> allowed) {
        McpToolCatalog mcp = new McpToolCatalog(List.of(new McpToolDefinition(
                "srv", "read", "Read", "Read-only lookup", Map.of("type", "object"), "srv.read")));

        assertThat(catalog.reviewToolNames(allowed)).isEmpty();
        assertThat(catalog.nativeDescriptors(ToolRole.REVIEW, mcp, allowed))
                .extracting(ToolDescriptor::name).containsExactly("srv.read");
    }

    @Test
    void reviewToolsIntersectConfiguredBuiltinsAndPreserveSelectedMcpTools() {
        McpToolCatalog mcp = new McpToolCatalog(List.of(new McpToolDefinition(
                "srv", "read", "Read", "Read-only lookup", Map.of("type", "object"), "srv.read")));
        Set<String> allowed = Set.of("cat", "get-issue", "branch-switcher", "write-file", "mvn", "unknown");

        assertThat(catalog.reviewToolNames(allowed)).containsExactlyInAnyOrder("cat", "get-issue");
        assertThat(catalog.nativeDescriptors(ToolRole.REVIEW, mcp, allowed))
                .extracting(ToolDescriptor::name).containsExactlyInAnyOrder("cat", "get-issue", "srv.read");
    }

    @Test
    void nativeDescriptors_coding_exposesFullCodingSurface() {
        List<ToolDescriptor> tools = catalog.nativeDescriptors(ToolRole.CODING, McpToolCatalog.empty(), null);
        Set<String> names = tools.stream().map(ToolDescriptor::name).collect(Collectors.toSet());
        assertThat(names).contains("write-file", "patch-file", "mkdir", "delete-file");
        assertThat(names).contains("branch-switcher", "rg", "find", "cat", "git-log", "git-blame", "tree");
        // Validation tools come from AgentConfigProperties defaults.
        for (String t : new AgentConfigProperties().getValidation().getAvailableTools()) {
            assertThat(names).as("validation tool exposed: %s", t).contains(t);
        }
        // Every descriptor has a non-null object schema.
        for (ToolDescriptor d : tools) {
            assertThat(d.jsonSchema()).as("schema for %s", d.name()).isNotNull();
            assertThat(d.jsonSchema().get("type").asString()).isEqualTo("object");
        }
    }

    @Test
    void nativeDescriptors_writer_isReadOnlySurface() {
        List<ToolDescriptor> tools = catalog.nativeDescriptors(ToolRole.WRITER, McpToolCatalog.empty(), null);
        Set<String> names = tools.stream().map(ToolDescriptor::name).collect(Collectors.toSet());
        assertThat(names).contains("branch-switcher", "rg", "find", "cat", "git-log", "git-blame", "tree",
                "get-issue", "search-issues");
        // No mutations, no validation on writer.
        assertThat(names).doesNotContain("write-file", "patch-file", "mkdir", "delete-file",
                "mvn", "gradle", "npm", "yarn", "dotnet", "cargo", "go", "python3", "make", "cmake",
                "execute");
    }

    @Test
    void nativeDescriptors_patchFileSchemaHasRequiredTypedProperties() {
        ToolDescriptor patch = catalog.nativeDescriptors(ToolRole.CODING, McpToolCatalog.empty(), null)
                .stream().filter(d -> d.name().equals("patch-file")).findFirst().orElseThrow();
        assertThat(patch.jsonSchema().get("properties").get("path").get("type").asString()).isEqualTo("string");
        assertThat(patch.jsonSchema().get("properties").get("search").get("type").asString()).isEqualTo("string");
        assertThat(patch.jsonSchema().get("properties").get("replacement").get("type").asString()).isEqualTo("string");
        var required = patch.jsonSchema().get("required");
        assertThat(required.isArray()).isTrue();
        assertThat(required.size()).isEqualTo(3);
    }

    @Test
    void nativeDescriptors_varargsToolHasArgsArray() {
        ToolDescriptor mvn = catalog.nativeDescriptors(ToolRole.CODING, McpToolCatalog.empty(), null)
                .stream().filter(d -> d.name().equals("mvn")).findFirst().orElseThrow();
        assertThat(mvn.jsonSchema().get("properties").get("args").get("type").asString()).isEqualTo("array");
        assertThat(mvn.jsonSchema().get("properties").get("args").get("items").get("type").asString())
                .isEqualTo("string");
    }

    @Test
    void nativeDescriptors_executeCarriesPositionalArgsAndAScriptExample() {
        ToolDescriptor execute = catalog.nativeDescriptors(ToolRole.CODING, McpToolCatalog.empty(), null)
                .stream().filter(d -> d.name().equals("execute")).findFirst().orElseThrow();
        assertThat(execute.jsonSchema().get("properties").get("args").get("type").asString()).isEqualTo("array");
        assertThat(execute.description())
                .contains("validation script")
                .contains("scripts/validate.sh");
    }

    @Test
    void nativeDescriptors_mcpToolsAreMergedIntoBothSurfaces() {
        McpToolDefinition mcpDef = new McpToolDefinition(
                "fake-server", "do-thing", "Do Thing", "Does a thing",
                Map.of("type", "object"), "fake-server.do-thing");
        McpToolCatalog mcp = new McpToolCatalog(List.of(mcpDef));
        Set<String> coding = catalog.nativeDescriptors(ToolRole.CODING, mcp, null).stream()
                .map(ToolDescriptor::name).collect(Collectors.toSet());
        Set<String> writer = catalog.nativeDescriptors(ToolRole.WRITER, mcp, null).stream()
                .map(ToolDescriptor::name).collect(Collectors.toSet());
        assertThat(coding).contains("fake-server.do-thing");
        assertThat(writer).contains("fake-server.do-thing");
    }

    @Test
    void nativeDescriptors_unknownValidationToolGetsGenericDescription() {
        AgentConfigProperties cfg = new AgentConfigProperties();
        cfg.getValidation().setAvailableTools(List.of("kubectl"));
        ToolCatalog c2 = new ToolCatalog(cfg);
        ToolDescriptor kubectl = c2.nativeDescriptors(ToolRole.CODING, McpToolCatalog.empty(), null)
                .stream().filter(d -> d.name().equals("kubectl")).findFirst().orElseThrow();
        assertThat(kubectl.description()).contains("kubectl");
    }

    // ---------- Built-in tool whitelist filtering (PR 4) ----------

    @Test
    void nativeDescriptors_whitelist_filtersBuiltinAndValidationButKeepsMcp() {
        McpToolDefinition mcpDef = new McpToolDefinition(
                "fake-server", "do-thing", "Do Thing", "Does a thing",
                Map.of("type", "object"), "fake-server.do-thing");
        McpToolCatalog mcp = new McpToolCatalog(List.of(mcpDef));
        Set<String> allowed = Set.of("cat", "rg", "mvn"); // arbitrary subset
        List<ToolDescriptor> coding = catalog.nativeDescriptors(ToolRole.CODING, mcp, allowed);
        Set<String> names = coding.stream().map(ToolDescriptor::name).collect(Collectors.toSet());
        assertThat(names).contains("cat", "rg", "mvn", "fake-server.do-thing");
        assertThat(names).doesNotContain("write-file", "patch-file", "mkdir", "delete-file",
                "find", "tree", "git-log", "git-blame", "branch-switcher", "gradle", "npm");
    }

    @Test
    void nativeDescriptors_emptyWhitelist_returnsOnlyMcp() {
        McpToolDefinition mcpDef = new McpToolDefinition(
                "srv", "tool", "T", "d", Map.of("type", "object"), "srv.tool");
        McpToolCatalog mcp = new McpToolCatalog(List.of(mcpDef));
        List<ToolDescriptor> coding = catalog.nativeDescriptors(
                ToolRole.CODING, mcp, Set.of());
        assertThat(coding).extracting(ToolDescriptor::name).containsExactly("srv.tool");
    }

    @Test
    void nameAccessors_whitelist_intersectAgainstAllowedSet() {
        Set<String> allowed = Set.of("write-file", "cat", "mvn", "get-issue");
        assertThat(catalog.fileToolNames(allowed)).containsExactly("write-file");
        assertThat(catalog.contextToolNames(allowed)).containsExactly("cat");
        assertThat(catalog.validationToolNames(allowed)).containsExactly("mvn");
        assertThat(catalog.writerRepositoryToolNames(allowed)).containsExactly("get-issue");
    }

    @Test
    void nameAccessors_nullWhitelist_returnsAllNames() {
        assertThat(catalog.fileToolNames(null)).isEqualTo(catalog.fileToolNames());
        assertThat(catalog.contextToolNames(null)).isEqualTo(catalog.contextToolNames());
        assertThat(catalog.validationToolNames(null)).isEqualTo(catalog.validationToolNames());
        assertThat(catalog.writerRepositoryToolNames(null)).isEqualTo(catalog.writerRepositoryToolNames());
    }

    @Test
    void usageHintsRideOnTheToolDefinitions() {
        assertThat(catalog.usageHint("cat")).isPresent();
        assertThat(catalog.usageHint("CTAGS-SIGNATURES")).as("normalized").isPresent();
        assertThat(catalog.usageHint("pr-test-write")).isPresent();
        assertThat(catalog.usageHint("execute")).as("validation tool").isPresent();
        assertThat(catalog.usageHint("npm")).as("npm strategy line").isPresent();
        assertThat(catalog.usageHint("yarn")).as("yarn strategy line").isPresent();
        // A tool that needs no strategy line contributes none.
        assertThat(catalog.usageHint("write-file")).isEmpty();
        assertThat(catalog.usageHint("mvn")).isEmpty();
        assertThat(catalog.usageHint("does-not-exist")).isEmpty();
    }

    @Test
    void reviewOutputToolsAreAProtocolSurfaceOfTheirOwn() {
        assertThat(catalog.reviewOutputToolNames()).containsExactly(
                "review-upsert-finding", "review-remove-finding", "review-get-draft",
                "review-set-assessment", "review-complete", "review-resolve-finding");
        for (String name : catalog.reviewOutputToolNames()) {
            assertThat(catalog.kindOf(name)).as(name).isEqualTo(ToolKind.REVIEW_OUTPUT);
            assertThat(catalog.isSilent(name)).as(name).isTrue();
        }
        // Not a repository capability an operator can grant or revoke: no other role sees them.
        for (ToolRole role : ToolRole.values()) {
            if (role == ToolRole.REVIEW_OUTPUT) {
                continue;
            }
            assertThat(catalog.builtinToolNames(role)).as(role.name())
                    .doesNotContainAnyElementsOf(catalog.reviewOutputToolNames());
        }
        List<ToolDescriptor> descriptors = catalog.reviewOutputDescriptors();
        assertThat(descriptors).extracting(ToolDescriptor::name)
                .containsExactlyInAnyOrderElementsOf(catalog.reviewOutputToolNames());

        // Evidence stays a typed array of objects: flattening it into strings would lose the
        // path/side/line structure the persisted finding needs.
        JsonNode evidence = descriptors.stream()
                .filter(descriptor -> descriptor.name().equals("review-upsert-finding"))
                .findFirst().orElseThrow()
                .jsonSchema().get("properties").get("evidence");
        assertThat(evidence.get("type").asString()).isEqualTo("array");
        assertThat(evidence.get("items").get("properties").get("side").get("enum").toString())
                .contains("BASE", "HEAD");
    }

    /**
     * The review tools describe what a field is for; how long it is and which problems are worth
     * reporting is the operator's role description's call, so no description prescribes either.
     */
    @Test
    void reviewOutputDescriptionsLeaveLengthAndScopeToTheOperatorPrompt() {
        List<ToolDescriptor> descriptors = catalog.reviewOutputDescriptors();
        String everything = descriptors.stream()
                .map(descriptor -> descriptor.description() + descriptor.jsonSchema().toString())
                .collect(Collectors.joining("\n"));
        assertThat(everything).doesNotContain("Several paragraphs", "what is done well",
                "unclear naming", "missing edge-case tests", "stylistic", "show it");

        JsonNode assessment = descriptors.stream()
                .filter(descriptor -> descriptor.name().equals("review-set-assessment"))
                .findFirst().orElseThrow().jsonSchema();
        assertThat(assessment.get("required").toString())
                .contains("summary", "conclusion")
                .doesNotContain("reviewedAreas", "limitations");
    }

    @Test
    void builtinToolNamesGroupsTheCatalogByRole() {
        assertThat(catalog.builtinToolNames(ToolRole.CODING))
                .contains("write-file", "cat", "execute-code", "mvn")
                // classification-only aliases are never advertised
                .doesNotContain("ripgrep", "grep", "pr-test-write");

        assertThat(catalog.builtinToolNames(ToolRole.PR_WORKFLOW))
                .contains("pr-test-write", "pr-test-run", "preview-url", "preview-status",
                        "attach-artifact", "unit-test-write", "doc-write", "doc-delete",
                        "i18n-write", "i18n-delete", "cve-impact-candidates", "cve-impact-verdict",
                        "cve-impact-complete")
                .doesNotContain("cat", "write-file", "mvn", "get-issue");

        assertThat(catalog.builtinToolNames(ToolRole.WRITER))
                .contains("cat", "branch-switcher", "get-issue", "search-issues", "execute-code")
                .doesNotContain("write-file", "mvn", "pr-test-write");
    }

    @Test
    void fileTransferToolsAreClassified() {
        assertThat(catalog.kindOf("download-file")).isEqualTo(ToolKind.FILE);
        assertThat(catalog.kindOf("upload-file")).isEqualTo(ToolKind.FILE);
        assertThat(catalog.kindOf("file-info")).isEqualTo(ToolKind.CONTEXT);
        assertThat(catalog.reviewToolNames(Set.of("download-file", "upload-file", "file-info")))
                .containsExactly("file-info");
        assertThat(catalog.builtinToolNames(ToolRole.WRITER))
                .contains("file-info").doesNotContain("download-file", "upload-file");
    }

    @Test
    void uploadIsTheOneFileToolThatDoesNotMutateTheWorkspace() {
        assertThat(catalog.mutatesWorkspace("download-file")).isTrue();
        assertThat(catalog.mutatesWorkspace("write-file")).isTrue();
        assertThat(catalog.mutatesWorkspace("upload-file")).isFalse();
        assertThat(catalog.mutatesWorkspace("file-info")).isFalse();
        assertThat(catalog.mutatesWorkspace("mvn")).isFalse();
    }

    @Test
    void fileTransferToolsReportTheEmptyAllowlist() {
        assertThat(catalog.missingConfiguration("download-file"))
                .contains("agent.file-transfer.download.allowed-hosts");
        assertThat(catalog.missingConfiguration("upload-file"))
                .contains("agent.file-transfer.upload.allowed-hosts");
        assertThat(catalog.missingConfiguration("write-file")).isEmpty();

        AgentConfigProperties config = new AgentConfigProperties();
        config.getFileTransfer().getDownload().setAllowedHosts(List.of("files.example.com"));
        config.getFileTransfer().getUpload().setAllowedHosts(List.of("up.example.com"));
        ToolCatalog configured = new ToolCatalog(config);
        assertThat(configured.missingConfiguration("download-file")).isEmpty();
        assertThat(configured.missingConfiguration("upload-file"))
                .contains("agent.file-transfer.upload.allowed-paths");
    }

    @Test
    void yarnHasADescriptionOfItsOwn() {
        assertThat(catalog.describeFor(ToolRole.CODING, "yarn"))
                .hasValueSatisfying(description -> assertThat(description).contains("Yarn"));
    }

}
