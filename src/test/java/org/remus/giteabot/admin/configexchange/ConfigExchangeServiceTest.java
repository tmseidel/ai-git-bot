package org.remus.giteabot.admin.configexchange;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.remus.giteabot.admin.AdminService;
import org.remus.giteabot.admin.AdminUserRepository;
import org.remus.giteabot.admin.AiIntegrationRepository;
import org.remus.giteabot.admin.BotRepository;
import org.remus.giteabot.admin.EncryptionService;
import org.remus.giteabot.admin.GitIntegrationRepository;
import org.remus.giteabot.admin.entity.AiIntegration;
import org.remus.giteabot.admin.GitIntegrationService;
import org.remus.giteabot.admin.entity.Bot;
import org.remus.giteabot.admin.entity.GitIntegration;
import org.remus.giteabot.ai.model.AiProviderType;
import org.remus.giteabot.eventhook.EventHookEndpointRepository;
import org.remus.giteabot.eventhook.EventHookEndpointService;
import org.remus.giteabot.eventhook.entity.EventHookEndpoint;
import org.remus.giteabot.prworkflow.config.DeploymentTargetRepository;
import org.remus.giteabot.prworkflow.config.WorkflowConfigurationRepository;
import org.remus.giteabot.prworkflow.config.WorkflowSelectionRepository;
import org.remus.giteabot.prworkflow.config.entity.WorkflowConfiguration;
import org.remus.giteabot.prworkflow.config.entity.WorkflowSelection;
import org.remus.giteabot.prworkflow.config.model.WorkflowConfigurationKind;
import org.remus.giteabot.secret.FakeSecretSource;
import org.remus.giteabot.secret.SecretSource;
import org.remus.giteabot.systemsettings.BotToolConfigurationRepository;
import org.remus.giteabot.systemsettings.McpConfigurationRepository;
import org.remus.giteabot.systemsettings.McpConfigurationService;
import org.remus.giteabot.systemsettings.BotToolSelectionRepository;
import org.remus.giteabot.systemsettings.SystemPromptRepository;
import org.remus.giteabot.systemsettings.entity.BotToolSelection;
import org.remus.giteabot.systemsettings.entity.McpConfiguration;
import org.remus.giteabot.systemsettings.entity.SystemPrompt;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.ClassPathResource;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * End-to-end check of the import path against the fixture the website generator emits.
 *
 * <p>The fixture is the contract between the two repositories: if either side renames a
 * field, this test and {@code website_test2/assets/trial.js} disagree and the build fails
 * here.</p>
 */
@SpringBootTest
@ActiveProfiles("test")
@Import(ConfigExchangeServiceTest.TestSecrets.class)
class ConfigExchangeServiceTest {

    private static final String COMPLEX_SECRET = "line1\nline2\"quoted\\slash";
    private static final String SSH_KEY = """
            -----BEGIN OPENSSH PRIVATE KEY-----
            test-only-key-material
            -----END OPENSSH PRIVATE KEY-----""";
    private static final Map<String, String> TEST_SECRETS = Map.ofEntries(
            Map.entry("ADMIN_PASSWORD", "resolved-admin-password"),
            Map.entry("AI_API_KEY", "resolved-api-key"),
            Map.entry("GIT_TOKEN", "resolved-git-token"),
            Map.entry("WEBHOOK_SECRET", "resolved-webhook-secret"),
            Map.entry("WEBHOOK_SIGNING_SECRET", "resolved-webhook-signing-secret"),
            Map.entry("HOOK_SECRET", "resolved-hook-secret"),
            Map.entry("HOOK_TOKEN", "resolved-hook-token"),
            Map.entry("COMPLEX_SECRET", COMPLEX_SECRET),
            Map.entry("SSH_KEY", SSH_KEY + "\n"),
            Map.entry("MCP_TOKEN", "resolved-mcp-token"),
            Map.entry("MCP_CLIENT_SECRET", "resolved-mcp-client-secret"),
            Map.entry("EMPTY", ""));

    private static final String FIXTURE = "configexchange/trial-config.json";

    @Autowired private ConfigExchangeService configExchangeService;
    @Autowired private AdminService adminService;
    @Autowired private AdminUserRepository adminUserRepository;
    @Autowired private AiIntegrationRepository aiIntegrationRepository;
    @Autowired private GitIntegrationRepository gitIntegrationRepository;
    @Autowired private WorkflowConfigurationRepository workflowConfigurationRepository;
    @Autowired private WorkflowSelectionRepository workflowSelectionRepository;
    @Autowired private BotRepository botRepository;
    @Autowired private SystemPromptRepository systemPromptRepository;
    @Autowired private BotToolConfigurationRepository botToolConfigurationRepository;
    @Autowired private BotToolSelectionRepository botToolSelectionRepository;
    @Autowired private EncryptionService encryptionService;
    @Autowired private EventHookEndpointRepository eventHookEndpointRepository;
    @Autowired private EventHookEndpointService eventHookEndpointService;
    @Autowired private DeploymentTargetRepository deploymentTargetRepository;
    @Autowired private GitIntegrationService gitIntegrationService;
    @Autowired private McpConfigurationRepository mcpConfigurationRepository;
    @Autowired private McpConfigurationService mcpConfigurationService;

    @BeforeEach
    void resetConfigTables() {
        eventHookEndpointRepository.deleteAll();
        botRepository.deleteAll();
        deploymentTargetRepository.deleteAll();
        mcpConfigurationRepository.deleteAll();
        workflowConfigurationRepository.deleteAll();
        aiIntegrationRepository.deleteAll();
        gitIntegrationRepository.deleteAll();
        adminUserRepository.deleteAll();
        // Rows a document may create must not leak into the next test: prompts are
        // rebuilt from the seed, non-default tool configurations are removed.
        systemPromptRepository.deleteAll();
        systemPromptRepository.save(defaultPrompt());
        botToolConfigurationRepository.findAll().stream()
                .filter(configuration -> !configuration.isDefaultEntry())
                .forEach(botToolConfigurationRepository::delete);
    }

    @Test
    void importsTheGeneratedDocument() throws IOException {
        int created = configExchangeService.importDocument(document());

        assertEquals(6, created, "admin + AI + Git + 2 workflow configurations + bot");
        assertTrue(adminService.findByUsername("trial-admin").isPresent());

        AiIntegration ai = aiIntegrationRepository.findByName("Trial AI").orElseThrow();
        assertEquals(AiProviderType.OPENAI, ai.getProviderType());
        assertEquals("deepseek-chat", ai.getModel());
        assertEquals("sk-trial-key", encryptionService.decrypt(ai.getApiKey()),
                "the plaintext key from the document must be encrypted on import");
        assertFalse(ai.isUseLegacyToolCalling(), "native tool calling stays the default");

        GitIntegration git = gitIntegrationRepository.findByName("Trial Git").orElseThrow();
        // The document still carries the former username, which is ignored.
        assertEquals("gitea-token", encryptionService.decrypt(git.getToken()));

        WorkflowConfiguration pr = workflowConfigurationRepository
                .findByName("Trial PR").orElseThrow();
        assertEquals(WorkflowConfigurationKind.PR, pr.getKind());
        assertEquals(List.of("agentic-review"), keys(pr.getId()));
        WorkflowConfiguration issues = workflowConfigurationRepository
                .findByName("Trial issues").orElseThrow();
        assertEquals(WorkflowConfigurationKind.ISSUE, issues.getKind());
        assertEquals(List.of("issue-coding"), keys(issues.getId()));

        Bot bot = botRepository.findByName("trial").orElseThrow();
        assertEquals("/api/webhook/11111111-2222-3333-4444-555555555555", bot.getWebhookPath());
        assertTrue(bot.isRunOnPrCreation());
        assertTrue(bot.isRunOnPrUpdate());
        assertTrue(bot.isRunOnIssueCreation());
        assertEquals(pr.getId(), bot.getWorkflowConfiguration().getId());
        assertEquals(issues.getId(), bot.getIssueWorkflowConfiguration().getId());
        assertEquals("0123456789abcdef0123456789abcdef",
                encryptionService.decrypt(bot.getWebhookSigningSecret()));
        assertNotNull(bot.getSystemPrompt(), "the seeded default prompt must be applied");
        assertNotNull(bot.getToolConfiguration(), "BotService assigns the default tool set");
        assertNull(bot.getMcpConfiguration(), "the document never enables MCP");
    }

    @Test
    void resolvesSecretReferencesInScalarCredentialFieldsDuringImport() throws IOException {
        ObjectNode root = (ObjectNode) document();
        firstEntry(root, "adminUsers").put("password", "${test:ADMIN_PASSWORD}");
        firstEntry(root, "aiIntegrations").put("apiKey", "${test:AI_API_KEY}");
        firstEntry(root, "gitIntegrations").put("token", "${test:GIT_TOKEN}");
        firstEntry(root, "bots")
                .put("webhookSecret", "${test:WEBHOOK_SECRET}")
                .put("webhookSigningSecret", "${test:WEBHOOK_SIGNING_SECRET}");
        eventHook(root, "Resolved hook", "https://hooks.example.test/secret")
                .put("secret", "${test:HOOK_SECRET}")
                .put("authorizationHeader", "Bearer ${test:HOOK_TOKEN}")
                .put("customHeaders", "{\"X-Api-Key\":\"${test:HOOK_TOKEN}\"}");

        configExchangeService.importDocument(root);

        var admin = adminUserRepository.findByUsername("trial-admin").orElseThrow();
        assertTrue(new BCryptPasswordEncoder().matches("resolved-admin-password",
                admin.getPasswordHash()), "the resolved admin password must be hashed");
        AiIntegration ai = aiIntegrationRepository.findByName("Trial AI").orElseThrow();
        assertEquals("resolved-api-key", encryptionService.decrypt(ai.getApiKey()));
        assertNotEquals("resolved-api-key", ai.getApiKey(),
                "the resolved credential must be encrypted at rest");
        GitIntegration git = gitIntegrationRepository.findByName("Trial Git").orElseThrow();
        assertEquals("resolved-git-token", encryptionService.decrypt(git.getToken()));
        Bot bot = botRepository.findByName("trial").orElseThrow();
        assertEquals("/api/webhook/resolved-webhook-secret", bot.getWebhookPath());
        assertEquals("resolved-webhook-signing-secret",
                encryptionService.decrypt(bot.getWebhookSigningSecret()));
        EventHookEndpoint endpoint = onlyEndpoint();
        assertEquals("resolved-hook-secret", eventHookEndpointService.decryptSecret(endpoint));
        assertNotEquals("resolved-hook-secret", endpoint.getSecret(),
                "the resolved webhook secret must be encrypted at rest");
        assertEquals("Bearer resolved-hook-token",
                eventHookEndpointService.decryptAuthorizationHeader(endpoint));
        assertEquals("resolved-hook-token", ConfigExchangeJson.mapper()
                .readTree(eventHookEndpointService.decryptCustomHeaders(endpoint))
                .path("X-Api-Key").asString());
        assertEquals("${test:AI_API_KEY}", root.path("aiIntegrations").get(0).path("apiKey").asString(),
                "resolving must not write a plaintext credential back into the caller's document");
    }

    @Test
    void resolvesSecretReferencesInsideJsonStringFieldsWithEscaping() throws IOException {
        ObjectNode root = (ObjectNode) document();
        deploymentTarget(root, """
                {"webhookUrl":"https://deploy.example.test/hook",\
                "sharedSecret":"${test:COMPLEX_SECRET}",\
                "nested":["prefix-${test:HOOK_TOKEN}"]}""");
        eventHook(root, "Complex hook", "https://hooks.example.test/complex")
                .put("customHeaders", "{\"X-Complex\":\"${test:COMPLEX_SECRET}\"}");

        configExchangeService.importDocument(root);

        JsonNode exported = configExchangeService.export();
        JsonNode config = ConfigExchangeJson.mapper().readTree(
                exported.path("deploymentTargets").get(0).path("configJson").asString());
        assertEquals(COMPLEX_SECRET, config.path("sharedSecret").asString());
        assertEquals("prefix-resolved-hook-token", config.path("nested").get(0).asString());
        JsonNode headers = ConfigExchangeJson.mapper().readTree(
                exported.path("eventHookEndpoints").get(0).path("customHeaders").asString());
        assertEquals(COMPLEX_SECRET, headers.path("X-Complex").asString(),
                "quotes, backslashes and newlines from a resolved value must stay valid JSON");
    }

    @Test
    void keepsEscapedSecretReferenceAsLiteralCredential() throws IOException {
        ObjectNode root = (ObjectNode) document();
        firstEntry(root, "aiIntegrations").put("apiKey", "$${test:AI_API_KEY}");

        configExchangeService.importDocument(root);

        AiIntegration ai = aiIntegrationRepository.findByName("Trial AI").orElseThrow();
        assertEquals("${test:AI_API_KEY}", encryptionService.decrypt(ai.getApiKey()));
    }

    @Test
    void rejectsUnresolvedSecretReferenceAndRollsBackTheWholeImport() throws IOException {
        ObjectNode root = (ObjectNode) document();
        firstEntry(root, "aiIntegrations").put("apiKey", "${test:MISSING}");

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> configExchangeService.importDocument(root));

        assertTrue(error.getMessage().startsWith("aiIntegrations[0]:"), error.getMessage());
        assertTrue(error.getMessage().contains("apiKey"), error.getMessage());
        assertTrue(error.getMessage().contains("${test:MISSING}"), error.getMessage());
        assertEquals(0, adminUserRepository.count(),
                "a later unresolved reference must roll back rows already written by the import");
        assertEquals(0, aiIntegrationRepository.count());
        assertTrue(adminService.isSetupRequired(), "the instance stays ready for /setup");
    }

    @Test
    void rejectsAdministratorReferenceThatResolvesToBlank() throws IOException {
        ObjectNode root = (ObjectNode) document();
        firstEntry(root, "adminUsers").put("password", "${test:EMPTY}");

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> configExchangeService.importDocument(root));

        assertTrue(error.getMessage().startsWith("adminUsers[0]:"), error.getMessage());
        assertTrue(error.getMessage().contains("empty value"), error.getMessage());
        assertEquals(0, adminUserRepository.count(),
                "an empty resolved password must not silently leave /setup claimable");
    }

    @Test
    void rejectsSigningSecretReferenceThatResolvesToEmpty() throws IOException {
        ObjectNode root = (ObjectNode) document();
        firstEntry(root, "bots").put("webhookSigningSecret", "${test:EMPTY}");

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> configExchangeService.importDocument(root));

        assertTrue(error.getMessage().startsWith("bots[0]:"), error.getMessage());
        assertTrue(error.getMessage().contains("webhookSigningSecret"), error.getMessage());
        assertTrue(error.getMessage().contains("empty value"), error.getMessage());
        assertEquals(0, botRepository.count(),
                "an empty signing secret must not import a bot without signature verification");
        assertEquals(0, adminUserRepository.count());
    }

    @Test
    void unescapesSecretReferenceEscapesInJsonFieldsWithoutAnyReference() throws IOException {
        ObjectNode root = (ObjectNode) document();
        deploymentTarget(root, """
                {"webhookUrl":"https://deploy.example.test/hook",\
                "sharedSecret":"$${test:HOOK_TOKEN}"}""");
        eventHook(root, "Escaped hook", "https://hooks.example.test/escaped")
                .put("customHeaders", "{\"X-Literal\":\"$${test:HOOK_TOKEN}\"}");

        configExchangeService.importDocument(root);

        JsonNode config = ConfigExchangeJson.mapper().readTree(encryptionService.decrypt(
                deploymentTargetRepository.findByName("Hooks").orElseThrow().getConfigJson()));
        assertEquals("${test:HOOK_TOKEN}", config.path("sharedSecret").asString());
        JsonNode headers = ConfigExchangeJson.mapper().readTree(
                eventHookEndpointService.decryptCustomHeaders(onlyEndpoint()));
        assertEquals("${test:HOOK_TOKEN}", headers.path("X-Literal").asString(),
                "an escape is unescaped even when the document holds no real reference");
    }

    @Test
    void resolvesSecretReferenceWhenOverridingAnExistingRow() throws IOException {
        configExchangeService.importDocument(document());
        ObjectNode root = (ObjectNode) document();
        firstEntry(root, "aiIntegrations").put("apiKey", "${test:AI_API_KEY}");

        configExchangeService.importDocument(root);

        AiIntegration ai = aiIntegrationRepository.findByName("Trial AI").orElseThrow();
        assertEquals("resolved-api-key", encryptionService.decrypt(ai.getApiKey()),
                "the merge into the existing row must use the resolved credential");
        assertEquals(1, aiIntegrationRepository.count());
    }

    @Test
    void resolvesSshPrivateKeyReference() throws IOException {
        ObjectNode root = (ObjectNode) document();
        firstEntry(root, "gitIntegrations")
                .put("transport", "SSH")
                .put("sshPrivateKey", "${test:SSH_KEY}")
                .put("sshKnownHosts", "[gitea.example.com]:2222 ssh-ed25519 AQID\n");

        configExchangeService.importDocument(root);

        GitIntegration git = gitIntegrationRepository.findByName("Trial Git").orElseThrow();
        assertEquals(SSH_KEY, gitIntegrationService.decryptSshPrivateKey(git));
        assertNotEquals(SSH_KEY, git.getSshPrivateKey(),
                "the resolved key must be encrypted at rest");
    }

    @Test
    void rejectsJsonFieldWithSecretReferenceThatIsNotValidJson() throws IOException {
        ObjectNode root = (ObjectNode) document();
        eventHook(root, "Broken hook", "https://hooks.example.test/broken")
                .put("customHeaders", "X-Api-Key: ${test:HOOK_TOKEN}");

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> configExchangeService.importDocument(root));

        assertTrue(error.getMessage().startsWith("eventHookEndpoints[0]:"), error.getMessage());
        assertTrue(error.getMessage().contains("not valid JSON"), error.getMessage());
        assertFalse(error.getMessage().contains("resolved-hook-token"), error.getMessage());
    }

    @ParameterizedTest
    @CsvSource({"aiIntegrations,apiKey", "adminUsers,password"})
    void rejectsNonStringCredential(String section, String field) throws IOException {
        ObjectNode root = (ObjectNode) document();
        firstEntry(root, section).put(field, 1234567890);

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> configExchangeService.importDocument(root));

        assertEquals(section + "[0]: " + field + " must be a string", error.getMessage());
    }

    @Test
    void resolvesOnlyTheCredentialFieldsOfAnMcpConfiguration() throws IOException {
        ObjectNode root = (ObjectNode) document();
        mcpConfiguration(root, """
                {"mcpServers": {"github": {
                  "url": "https://mcp.example.test/${test:MCP_TOKEN}",
                  "authorization_token": "${test:MCP_TOKEN}",
                  "headers": {"X-Rotating": "$${test:MCP_TOKEN}"},
                  "oauth": {"token_url": "https://idp.example.test/token", "client_id": "bot",
                            "client_secret": "${test:MCP_CLIENT_SECRET}"}}}}""");

        configExchangeService.importDocument(root);

        McpConfiguration configuration = mcpConfigurationRepository.findByName("Trial MCP").orElseThrow();
        JsonNode server = ConfigExchangeJson.mapper()
                .readTree(mcpConfigurationService.getDecryptedJsonContent(configuration))
                .path("mcpServers").path("github");
        assertEquals("resolved-mcp-token", server.path("authorization_token").asString());
        assertEquals("resolved-mcp-client-secret", server.path("oauth").path("client_secret").asString());
        assertEquals("${test:MCP_TOKEN}", server.path("headers").path("X-Rotating").asString(),
                "an escaped reference is stored as a reference, for the MCP client to resolve per request");
        assertEquals("https://mcp.example.test/${test:MCP_TOKEN}", server.path("url").asString(),
                "a reference in the URL must never be resolved: the URL is logged");
    }

    @Test
    void rejectsUnresolvedMcpCredentialReference() throws IOException {
        ObjectNode root = (ObjectNode) document();
        mcpConfiguration(root, """
                [{"name": "github", "url": "https://mcp.example.test/mcp",
                  "authorization_token": "${test:MISSING}"}]""");

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> configExchangeService.importDocument(root));

        assertTrue(error.getMessage().startsWith("mcpConfigurations[0]:"), error.getMessage());
        assertTrue(error.getMessage().contains("jsonContent[0].authorization_token"), error.getMessage());
        assertEquals(0, mcpConfigurationRepository.count());
    }

    @Test
    void exportEscapesStoredReferencesSoThatAReImportKeepsThem() throws IOException {
        ObjectNode root = (ObjectNode) document();
        firstEntry(root, "aiIntegrations").put("apiKey", "$${test:AI_API_KEY}");
        mcpConfiguration(root, """
                {"mcpServers": {"github": {
                  "url": "https://mcp.example.test/${test:MCP_TOKEN}",
                  "authorization_token": "$${test:MISSING}",
                  "headers": {"X-Literal": "$$${test:MCP_TOKEN}"}}}}""");
        deploymentTarget(root, "{\"sharedSecret\":\"$${test:HOOK_TOKEN}\"}");
        eventHook(root, "Escaped hook", "https://hooks.example.test/escaped")
                .put("customHeaders", "{\"X-Literal\":\"$${test:HOOK_TOKEN}\"}");
        configExchangeService.importDocument(root);

        ObjectNode exported = configExchangeService.export();
        assertEquals("$${test:AI_API_KEY}",
                exported.path("aiIntegrations").get(0).path("apiKey").asString());
        resetConfigTables();
        firstEntry(exported, "adminUsers").put("password", "another-password");
        configExchangeService.importDocument(exported);

        AiIntegration ai = aiIntegrationRepository.findByName("Trial AI").orElseThrow();
        assertEquals("${test:AI_API_KEY}", encryptionService.decrypt(ai.getApiKey()));
        JsonNode server = ConfigExchangeJson.mapper()
                .readTree(mcpConfigurationService.getDecryptedJsonContent(
                        mcpConfigurationRepository.findByName("Trial MCP").orElseThrow()))
                .path("mcpServers").path("github");
        assertEquals("${test:MISSING}", server.path("authorization_token").asString(),
                "a reference for request time must neither be resolved nor reject the document");
        assertEquals("$${test:MCP_TOKEN}", server.path("headers").path("X-Literal").asString(),
                "text the MCP client reads as an escape stays an escape");
        assertEquals("https://mcp.example.test/${test:MCP_TOKEN}", server.path("url").asString(),
                "the URL is not a credential, so it is not escaped either");
        assertEquals("{\"sharedSecret\":\"${test:HOOK_TOKEN}\"}", encryptionService.decrypt(
                deploymentTargetRepository.findByName("Hooks").orElseThrow().getConfigJson()));
        assertEquals("{\"X-Literal\":\"${test:HOOK_TOKEN}\"}",
                eventHookEndpointService.decryptCustomHeaders(onlyEndpoint()));
    }

    @Test
    void exportsAMalformedJsonFieldAsStored() throws IOException {
        ObjectNode root = (ObjectNode) document();
        eventHook(root, "Broken hook", "https://hooks.example.test/broken");
        configExchangeService.importDocument(root);
        eventHookEndpointService.save(onlyEndpoint(), null, null, "X-Api-Key: ${test:HOOK_TOKEN}");

        JsonNode exported = configExchangeService.export();

        assertEquals("X-Api-Key: ${test:HOOK_TOKEN}",
                exported.path("eventHookEndpoints").get(0).path("customHeaders").asString(),
                "one malformed row must not make the export unavailable");
    }

    @Test
    void secondImportCreatesNothing() throws IOException {
        configExchangeService.importDocument(document());

        assertEquals(0, configExchangeService.importDocument(document()));
        assertEquals(1, botRepository.findAll().size());
    }

    @Test
    void rejectsWorkflowKeyOfTheOtherKindAndNamesTheEntry() throws IOException {
        ObjectNode root = (ObjectNode) document();
        ObjectNode selection = (ObjectNode) root.path("workflowConfigurations").get(1)
                .path("selectedWorkflows").get(0);
        selection.put("workflowKey", "review");

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> configExchangeService.importDocument(root));

        assertTrue(error.getMessage().startsWith("workflowConfigurations[1]:"),
                () -> "message should name the entry, was: " + error.getMessage());
        assertTrue(error.getMessage().contains("is a pull-request workflow"),
                () -> "message should explain the kind mismatch, was: " + error.getMessage());
    }

    @Test
    void rejectsAnInvalidLearningConfigurationAndNamesTheEntry() throws IOException {
        ObjectNode root = (ObjectNode) document();
        ObjectNode selection = (ObjectNode) root.path("workflowConfigurations").get(0)
                .path("selectedWorkflows").get(0);
        var params = selection.putArray("params");
        params.addObject().put("name", "learningMode").put("value", "EVERYTHING");
        params.addObject().put("name", "learningMaintainers").put("value", "alex");

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> configExchangeService.importDocument(root));

        assertTrue(error.getMessage().contains("agentic-review"),
                () -> "message should name the workflow, was: " + error.getMessage());
        assertTrue(error.getMessage().contains("learningMode"),
                () -> "message should name the field, was: " + error.getMessage());
    }

    @Test
    void rejectsReferenceToUndeclaredIntegration() throws IOException {
        ObjectNode root = (ObjectNode) document();
        firstEntry(root, "bots").putObject("aiIntegration").put("name", "Missing AI");

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> configExchangeService.importDocument(root));

        assertTrue(error.getMessage().contains("Missing AI"), error.getMessage());
        assertTrue(error.getMessage().contains("does not declare"), error.getMessage());
    }

    @Test
    void exportedDocumentReImportsWithoutDuplicatingSeeds() throws IOException {
        configExchangeService.importDocument(document());

        JsonNode exported = configExchangeService.export();

        assertEquals("sk-trial-key", exported.path("aiIntegrations").get(0).path("apiKey").asString(),
                "export must decrypt, never ship ciphertext");
        assertEquals("trial-admin",
                exported.path("adminUsers").get(0).path("username").asString());
        assertTrue(exported.path("adminUsers").get(0).path("passwordHash").isMissingNode(),
                "password hashes must never be exported");
        assertEquals("Trial AI",
                exported.path("bots").get(0).path("aiIntegration").path("name").asString(),
                "associations are flattened to name references");
        // The PR-kind view of findAll() must not hide the issue configuration: a bot references
        // it, so a document without it cannot be re-imported anywhere else.
        assertTrue(exported.path("workflowConfigurations").toString().contains("\"Trial issues\""),
                "the ISSUE-kind configuration belongs in the export too");

        // An export carries no password, so it cannot set an instance up: refused as a whole
        // before a single row is written, instead of being applied and then re-applied on
        // every start while /setup stays claimable.
        IllegalArgumentException refused = assertThrows(IllegalArgumentException.class,
                () -> configExchangeService.importDocument(exported));
        assertTrue(refused.getMessage().startsWith("adminUsers:"), refused.getMessage());

        // With a password added it is a document again, and re-importing it into the instance
        // it came from adds nothing.
        ((ObjectNode) exported.path("adminUsers").get(0)).put("password", "another-password");
        assertEquals(0, configExchangeService.importDocument(exported));
    }

    @Test
    void refusesADocumentWithoutAnAdministratorPasswordAndImportsNothing() throws IOException {
        ObjectNode root = (ObjectNode) document();
        firstEntry(root, "adminUsers").remove("password");

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> configExchangeService.importDocument(root));

        assertTrue(error.getMessage().startsWith("adminUsers:"),
                () -> "message should name the section, was: " + error.getMessage());
        assertTrue(error.getMessage().contains("password"), error.getMessage());
        assertEquals(0, botRepository.count(), "a refused document imports nothing at all");
        assertEquals(0, aiIntegrationRepository.count());
        assertTrue(adminService.isSetupRequired(),
                "and it leaves the instance unconfigured, which is what /setup is for");
    }

    @Test
    void refusesADocumentWithoutAnyAdminSection() throws IOException {
        ObjectNode root = (ObjectNode) document();
        root.remove("adminUsers");

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> configExchangeService.importDocument(root));

        assertTrue(error.getMessage().startsWith("adminUsers:"), error.getMessage());
        assertEquals(0, botRepository.count());
    }

    @Test
    void aDocumentCanDeclareItsOwnSystemPromptAndToolConfiguration() throws IOException {
        ObjectNode root = (ObjectNode) document();
        root.putArray("systemPrompts").addObject()
                .put("name", "Trial prompt")
                .put("reviewSystemPrompt", "custom review")
                .put("reviewAgentSystemPrompt", "custom agent review")
                .put("issueAgentSystemPrompt", "custom issue")
                .put("writerAgentSystemPrompt", "custom writer")
                .put("e2ePlannerSystemPrompt", "custom planner")
                .put("e2eAuthorSystemPrompt", "custom author")
                .put("e2eRunnerSystemPrompt", "custom runner")
                .put("unitTestAuthorSystemPrompt", "custom unit test")
                .put("readmeSyncSystemPrompt", "custom readme")
                .put("i18nCoverageSystemPrompt", "custom i18n");
        ObjectNode tools = root.putArray("botToolConfigurations").addObject();
        tools.put("name", "Trial tools");
        tools.putArray("selectedTools").addObject().put("toolName", "rg").put("toolKind", "CONTEXT");

        ObjectNode bot = (ObjectNode) root.path("bots").get(0);
        bot.putObject("systemPrompt").put("name", "Trial prompt");
        bot.putObject("toolConfiguration").put("name", "Trial tools");

        configExchangeService.importDocument(root);

        Bot saved = botRepository.findByName("trial").orElseThrow();
        assertEquals("Trial prompt", saved.getSystemPrompt().getName());
        assertEquals("custom review", saved.getSystemPrompt().getReviewSystemPrompt());
        assertEquals("Trial tools", saved.getToolConfiguration().getName());
        assertEquals(List.of("rg"), toolNames(saved.getToolConfiguration().getId()));
    }

    @Test
    void aDocumentOverridesTheSeededRowItDeclares() throws IOException {
        ObjectNode root = (ObjectNode) document();
        root.putArray("systemPrompts").addObject()
                .put("name", "Default")
                .put("reviewSystemPrompt", "document review prompt");
        ObjectNode tools = root.putArray("botToolConfigurations").addObject();
        tools.put("name", "Default");
        tools.putArray("selectedTools").addObject()
                .put("toolName", "injected-tool").put("toolKind", "CONTEXT");

        configExchangeService.importDocument(root);

        SystemPrompt prompt = systemPromptRepository.findByDefaultEntryTrue().orElseThrow();
        assertEquals("document review prompt", prompt.getReviewSystemPrompt(),
                "a declared field overrides the seeded value");
        assertEquals("review-agent", prompt.getReviewAgentSystemPrompt(),
                "fields the document does not declare keep their seeded value");
        assertTrue(prompt.isDefaultEntry(), "a document cannot move the default flag");

        Bot saved = botRepository.findByName("trial").orElseThrow();
        assertTrue(saved.getToolConfiguration().isDefaultEntry());
        assertEquals(List.of("injected-tool"), toolNames(saved.getToolConfiguration().getId()),
                "declared selectedTools replace the seeded tool set");
    }

    @Test
    void aFallbackIntegrationIsExportedFirstAndResolvedByNameOnImport() throws IOException {
        configExchangeService.importDocument(document());
        // Created after "Trial AI", so a plain id order would export the reference before its target.
        AiIntegration reserve = new AiIntegration();
        reserve.setName("Reserve AI");
        reserve.setProviderType(AiProviderType.OPENAI);
        reserve.setApiUrl("https://api.deepseek.com");
        reserve.setModel("deepseek-chat");
        reserve = aiIntegrationRepository.save(reserve);
        AiIntegration main = aiIntegrationRepository.findByName("Trial AI").orElseThrow();
        main.setFallbackIntegration(reserve);
        aiIntegrationRepository.save(main);

        ObjectNode exported = (ObjectNode) configExchangeService.export();

        JsonNode integrations = exported.path("aiIntegrations");
        assertEquals("Reserve AI", integrations.get(0).path("name").asString(), "the fallback comes first");
        assertEquals("Trial AI", integrations.get(1).path("name").asString());
        assertEquals("Reserve AI", integrations.get(1).path("fallbackIntegration").path("name").asString(),
                "the fallback travels as a name reference");

        resetConfigTables();
        ((ObjectNode) exported.path("adminUsers").get(0)).put("password", "another-password");
        configExchangeService.importDocument(exported);

        AiIntegration imported = aiIntegrationRepository.findByName("Trial AI").orElseThrow();
        assertEquals("Reserve AI", imported.getFallbackIntegration().getName());
    }

    @Test
    void anExportedEndpointKeepsItsBotScope() throws IOException {
        ObjectNode root = (ObjectNode) document();
        eventHook(root, "Ops hook", "https://ops.example/hook")
                .putObject("bot").put("name", "trial");

        configExchangeService.importDocument(root);

        Long botId = botRepository.findByName("trial").orElseThrow().getId();
        assertEquals(botId, onlyEndpoint().getBotId(),
                "a declared bot reference binds the endpoint to that bot");

        JsonNode exported = configExchangeService.export();
        JsonNode endpoint = exported.path("eventHookEndpoints").get(0);
        assertEquals("trial", endpoint.path("bot").path("name").asString(),
                "the bot travels as a reference, not as its internal id");
        assertTrue(endpoint.path("botId").isMissingNode(),
                "internal ids never reach the document");

        // An export carries no admin password, so it is a document again only once one is added.
        ((ObjectNode) exported.path("adminUsers").get(0)).put("password", "another-password");
        assertEquals(0, configExchangeService.importDocument(exported),
                "re-importing the export creates no second endpoint");
        assertEquals(1, eventHookEndpointRepository.count());
        assertEquals(botId, onlyEndpoint().getBotId(),
                "the scope survives the round trip instead of becoming global — a null botId "
                        + "means the endpoint receives every bot's events");
    }

    @Test
    void anUnscopedEndpointStaysGlobal() throws IOException {
        ObjectNode root = (ObjectNode) document();
        eventHook(root, "Ops hook", "https://ops.example/hook");

        configExchangeService.importDocument(root);

        assertNull(onlyEndpoint().getBotId());
        JsonNode endpoint = configExchangeService.export().path("eventHookEndpoints").get(0);
        assertTrue(endpoint.path("bot").isMissingNode(), "no scope is exported");
    }

    @Test
    void rejectsAnEndpointScopedToAnUndeclaredBot() throws IOException {
        ObjectNode root = (ObjectNode) document();
        eventHook(root, "Ops hook", "https://ops.example/hook")
                .putObject("bot").put("name", "ghost");

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> configExchangeService.importDocument(root));

        assertTrue(error.getMessage().startsWith("eventHookEndpoints[0]:"),
                () -> "message should name the entry, was: " + error.getMessage());
        assertTrue(error.getMessage().contains("ghost"), error.getMessage());
    }

    private EventHookEndpoint onlyEndpoint() {
        List<EventHookEndpoint> endpoints = eventHookEndpointRepository.findAll();
        assertEquals(1, endpoints.size());
        return endpoints.getFirst();
    }

    private List<String> toolNames(Long configurationId) {
        return botToolSelectionRepository.findByConfigurationId(configurationId).stream()
                .map(BotToolSelection::getToolName)
                .toList();
    }

    private JsonNode document() throws IOException {
        String json = new ClassPathResource(FIXTURE).getContentAsString(StandardCharsets.UTF_8);
        return ConfigExchangeJson.mapper().readTree(json);
    }

    private List<String> keys(Long configurationId) {
        return workflowSelectionRepository.findByConfigurationId(configurationId).stream()
                .map(WorkflowSelection::getWorkflowKey)
                .toList();
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class TestSecrets {

        @Bean
        SecretSource testSecretSource() {
            return FakeSecretSource.of("test", TEST_SECRETS);
        }
    }

    /** The first entry of a document section, to override one of its fields. */
    private static ObjectNode firstEntry(ObjectNode root, String section) {
        return (ObjectNode) root.path(section).get(0);
    }

    /** Adds the MCP configuration "Trial MCP" to the document. */
    private static void mcpConfiguration(ObjectNode root, String jsonContent) {
        root.putArray("mcpConfigurations").addObject()
                .put("name", "Trial MCP")
                .put("jsonContent", jsonContent);
    }

    /** Adds the webhook deployment target "Hooks" to the document. */
    private static void deploymentTarget(ObjectNode root, String configJson) {
        root.putArray("deploymentTargets").addObject()
                .put("name", "Hooks")
                .put("strategyType", "WEBHOOK")
                .put("configJson", configJson);
    }

    /** Adds an outgoing webhook for completed PR workflows to the document. */
    private static ObjectNode eventHook(ObjectNode root, String name, String url) {
        return root.putArray("eventHookEndpoints").addObject()
                .put("name", name)
                .put("url", url)
                .put("eventTypes", "PR_WORKFLOW_COMPLETED");
    }

    private static SystemPrompt defaultPrompt() {
        SystemPrompt prompt = new SystemPrompt();
        prompt.setName("Default");
        prompt.setReviewSystemPrompt("review");
        prompt.setReviewAgentSystemPrompt("review-agent");
        prompt.setIssueAgentSystemPrompt("issue-agent");
        prompt.setWriterAgentSystemPrompt("writer-agent");
        prompt.setE2ePlannerSystemPrompt("e2e-planner");
        prompt.setE2eAuthorSystemPrompt("e2e-author");
        prompt.setE2eRunnerSystemPrompt("e2e-runner");
        prompt.setUnitTestAuthorSystemPrompt("unit-test");
        prompt.setReadmeSyncSystemPrompt("readme-sync");
        prompt.setI18nCoverageSystemPrompt("i18n");
        prompt.setDefaultEntry(true);
        return prompt;
    }
}
