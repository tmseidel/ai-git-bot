package org.remus.giteabot.ai.openrouter;

import org.remus.giteabot.ai.model.AiProviderType;
import com.sun.net.httpserver.HttpServer;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.remus.giteabot.admin.AiIntegrationConcurrencyLimiter;
import org.remus.giteabot.admin.AiIntegrationRepository;
import org.remus.giteabot.admin.AiIntegrationService;
import org.remus.giteabot.admin.EncryptionService;
import org.remus.giteabot.admin.entity.AiIntegration;
import org.remus.giteabot.ai.AiProviderRegistry;
import org.remus.giteabot.config.ApplicationName;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.boot.http.client.ClientHttpRequestFactoryBuilder;
import org.springframework.boot.http.client.HttpClientSettings;
import org.springframework.boot.http.client.HttpRedirects;
import org.springframework.boot.info.BuildProperties;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.ClientHttpRequestFactory;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.headerDoesNotExist;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

@ExtendWith(MockitoExtension.class)
class OpenRouterConfigurationTest {
    private MockRestServiceServer server;
    @Mock private AiIntegrationRepository repository;
    @Mock private EncryptionService encryption;
    @Mock private AiIntegrationConcurrencyLimiter concurrencyLimiter;
    @Mock private ObjectProvider<RestClient.Builder> builders;
    private AiIntegrationService service;

    @BeforeEach
    void setUp() {
        RestClient.Builder http = RestClient.builder();
        when(builders.getObject()).thenReturn(http);
        service = new AiIntegrationService(repository, encryption,
                new AiProviderRegistry(List.of(new OpenRouterProviderMetadata(builders, ClientHttpRequestFactoryBuilder.detect(),
                        HttpClientSettings.defaults(), applicationName()))),
                concurrencyLimiter);
        server = MockRestServiceServer.bindTo(http).build();
    }

    @ParameterizedTest
    @EnumSource(OpenRouterRegion.class)
    void saveChecksTheKeyAtTheSelectedOfficialHost(OpenRouterRegion region) {
        server.expect(requestTo(region.getApiRoot() + "/v1/key"))
                .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer test-key"))
                .andRespond(withSuccess("""
                        {"data":{"is_management_key":false,"is_provisioning_key":false,
                         "allowed_data_regions":["global","europe","us"],"unknown_field":"ignored"}}
                        """, MediaType.APPLICATION_JSON));
        when(encryption.encrypt("test-key")).thenReturn("encrypted-key");
        when(repository.save(any())).thenAnswer(call -> call.getArgument(0));
        AiIntegration integration = integration();
        integration.setOpenRouterRegion(region);

        AiIntegration saved = service.save(integration);

        assertThat(saved.getApiUrl()).isEqualTo(region.getApiRoot());
        assertThat(saved.getApiKey()).isEqualTo("encrypted-key");
        verify(encryption).encrypt("test-key");
        server.verify();
    }

    /**
     * OpenRouter builds its own request factory (it must not follow redirects), but from the
     * application's builder, so it gets the configured connection pool like every other client.
     */
    @Test
    @SuppressWarnings("unchecked")
    void buildsItsRequestFactoryFromTheApplicationsBuilder() {
        ClientHttpRequestFactoryBuilder<ClientHttpRequestFactory> applicationBuilder =
                mock(ClientHttpRequestFactoryBuilder.class);
        when(applicationBuilder.build(any(HttpClientSettings.class))).thenReturn(new SimpleClientHttpRequestFactory());

        new OpenRouterProviderMetadata(builders, applicationBuilder, HttpClientSettings.defaults(), applicationName());

        verify(applicationBuilder).build(any(HttpClientSettings.class));
    }

    @Test
    void keyCheckRequestsCarryNoAppAttribution() {
        server.expect(requestTo("https://openrouter.ai/api/v1/key"))
                .andExpect(headerDoesNotExist("HTTP-Referer"))
                .andExpect(headerDoesNotExist("X-OpenRouter-Title"))
                .andRespond(withSuccess("""
                        {"data":{"is_management_key":false,"is_provisioning_key":false,
                         "allowed_data_regions":["global","europe","us"]}}
                        """, MediaType.APPLICATION_JSON));
        when(encryption.encrypt("test-key")).thenReturn("encrypted-key");
        when(repository.save(any())).thenAnswer(call -> call.getArgument(0));

        assertThat(service.save(integration()).getApiKey()).isEqualTo("encrypted-key");
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{}", "{\"data\":{}}",
            "{\"data\":{\"is_management_key\":true,\"is_provisioning_key\":false}}",
            "{\"data\":{\"is_management_key\":false,\"is_provisioning_key\":true}}",
            "{\"data\":{\"is_management_key\":\"false\",\"is_provisioning_key\":false}}",
            "{\"data\":{\"is_management_key\":false}}"
    })
    void unverifiedOrAdministrativeKeysAreNotEncryptedOrSaved(String response) {
        server.expect(requestTo("https://openrouter.ai/api/v1/key"))
                .andRespond(withSuccess(response, MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> service.save(integration())).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("inference key");

        verifyNoInteractions(encryption, repository);
        server.verify();
    }

    @Test
    void regionalRouteNeedsAccountEligibility() {
        server.expect(requestTo("https://eu.openrouter.ai/api/v1/key"))
                .andRespond(withSuccess("""
                        {"data":{"is_management_key":false,"is_provisioning_key":false,"allowed_data_regions":["global"]}}
                        """, MediaType.APPLICATION_JSON));
        AiIntegration integration = integration();
        integration.setOpenRouterRegion(OpenRouterRegion.EU);

        assertThatThrownBy(() -> service.save(integration)).hasMessageContaining("selected region");

        verifyNoInteractions(encryption, repository);
        server.verify();
    }

    @Test
    void omittedRegionsAllowVerifiedInferenceKeyOnGlobalRoute() {
        server.expect(requestTo("https://openrouter.ai/api/v1/key"))
                .andRespond(withSuccess("""
                        {"data":{"is_management_key":false,"is_provisioning_key":false}}
                        """, MediaType.APPLICATION_JSON));
        when(encryption.encrypt("test-key")).thenReturn("encrypted-key");
        when(repository.save(any())).thenAnswer(call -> call.getArgument(0));

        assertThat(service.save(integration()).getApiKey()).isEqualTo("encrypted-key");
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(strings = {"[]", "[\"europe\"]", "null", "\"global\"", "{}", "[true]"})
    void explicitRegionRestrictionsMustAllowGlobalRouting(String regions) {
        server.expect(requestTo("https://openrouter.ai/api/v1/key"))
                .andRespond(withSuccess("""
                        {"data":{"is_management_key":false,"is_provisioning_key":false,"allowed_data_regions":%s}}
                        """.formatted(regions), MediaType.APPLICATION_JSON));
        AiIntegration integration = integration();

        assertThatThrownBy(() -> service.save(integration)).hasMessageContaining("selected region");

        verifyNoInteractions(encryption, repository);
        server.verify();
    }

    @ParameterizedTest
    @EnumSource(value = OpenRouterRegion.class, names = {"EU", "US"})
    void omittedRegionsCannotAuthorizeRegionalRoutes(OpenRouterRegion region) {
        server.expect(requestTo(region.getApiRoot() + "/v1/key"))
                .andRespond(withSuccess("""
                        {"data":{"is_management_key":false,"is_provisioning_key":false}}
                        """, MediaType.APPLICATION_JSON));
        AiIntegration integration = integration();
        integration.setOpenRouterRegion(region);

        assertThatThrownBy(() -> service.save(integration)).hasMessageContaining("selected region");

        verifyNoInteractions(encryption, repository);
        server.verify();
    }

    @Test
    void keyErrorsExposeOnlyASafeStatus() {
        server.expect(requestTo("https://openrouter.ai/api/v1/key"))
                .andRespond(withStatus(HttpStatus.UNAUTHORIZED).body("sensitive-account-and-key-data"));

        assertThatThrownBy(() -> service.save(integration())).hasMessageContaining("HTTP 401")
                .hasMessageNotContaining("sensitive").hasNoCause();

        verifyNoInteractions(encryption, repository);
        server.verify();
    }

    @Test
    void explicitClearOfRequiredOpenRouterKeyIsRejectedBeforeAnAuthenticatedRequest() {
        AiIntegration integration = integration();
        integration.setId(1L);
        integration.setApiKey("");

        assertThatThrownBy(() -> service.save(integration, true))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("inference API key");

        verifyNoInteractions(encryption, repository);
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(strings = {"region", "privacy", "model", "cap", "context", "flavor", "key"})
    void invalidSettingsDoNotSendCredentialsOrPersist(String invalidSetting) {
        AiIntegration integration = integration();
        switch (invalidSetting) {
            case "region" -> integration.setOpenRouterRegion(null);
            case "privacy" -> integration.setOpenRouterDataCollection(null);
            case "model" -> integration.setModel("");
            case "cap" -> integration.setMaxTokens(0);
            case "context" -> integration.setContextWindowTokens(0);
            case "flavor" -> integration.setModelFlavor("no_reasoning");
            case "key" -> integration.setApiKey("");
            default -> throw new AssertionError(invalidSetting);
        }

        assertThatThrownBy(() -> service.save(integration)).isInstanceOf(IllegalArgumentException.class);

        verifyNoInteractions(repository, encryption);
        server.verify();
    }

    @Test
    void blankKeyKeepsTheStoredKeyWithoutDecryptionOrRemoteVerification() {
        AiIntegration existing = integration();
        existing.setApiKey("stored-ciphertext");
        when(repository.findById(1L)).thenReturn(Optional.of(existing));
        when(repository.save(any())).thenAnswer(call -> call.getArgument(0));
        AiIntegration updated = integration();
        updated.setId(1L);
        updated.setApiKey("");

        assertThat(service.save(updated).getApiKey()).isEqualTo("stored-ciphertext");

        verifyNoInteractions(encryption);
        server.verify();
    }

    @Test
    void regionChangeRechecksRetainedKeyAtSelectedHost() {
        AiIntegration existing = integration();
        existing.setId(1L);
        existing.setApiKey("stored-ciphertext");
        when(repository.findById(1L)).thenReturn(Optional.of(existing));
        when(encryption.decrypt("stored-ciphertext")).thenReturn("retained-key");
        when(repository.save(any())).thenAnswer(call -> call.getArgument(0));
        AiIntegration updated = integration();
        updated.setId(1L);
        updated.setApiKey("");
        updated.setOpenRouterRegion(OpenRouterRegion.EU);
        server.expect(requestTo("https://eu.openrouter.ai/api/v1/key"))
                .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer retained-key"))
                .andRespond(withSuccess("""
                        {"data":{"is_management_key":false,"is_provisioning_key":false,
                         "allowed_data_regions":["global","europe"]}}
                        """, MediaType.APPLICATION_JSON));

        assertThat(service.save(updated).getApiKey()).isEqualTo("stored-ciphertext");
        assertThat(updated.getApiUrl()).isEqualTo("https://eu.openrouter.ai/api");
        server.verify();
    }

    @Test
    void regionChangeWithoutEntitlementCannotPersist() {
        AiIntegration existing = integration();
        existing.setId(1L);
        existing.setApiKey("stored-ciphertext");
        when(repository.findById(1L)).thenReturn(Optional.of(existing));
        when(encryption.decrypt("stored-ciphertext")).thenReturn("retained-key");
        AiIntegration updated = integration();
        updated.setId(1L);
        updated.setApiKey("");
        updated.setOpenRouterRegion(OpenRouterRegion.EU);
        server.expect(requestTo("https://eu.openrouter.ai/api/v1/key"))
                .andRespond(withSuccess("""
                        {"data":{"is_management_key":false,"is_provisioning_key":false,
                         "allowed_data_regions":["global"]}}
                        """, MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> service.save(updated)).hasMessageContaining("selected region");
        verify(repository, never()).save(any());
        server.verify();
    }

    @Test
    @SuppressWarnings("unchecked")
    void redirectCannotForwardTheKeyEvenWhenGlobalRedirectsAreEnabled() throws Exception {
        HttpServer local = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        AtomicInteger forwarded = new AtomicInteger();
        local.createContext("/redirect", exchange -> {
            exchange.getResponseHeaders().set("Location", "http://localhost:" + local.getAddress().getPort() + "/target");
            exchange.sendResponseHeaders(307, -1);
            exchange.close();
        });
        local.createContext("/target", exchange -> {
            forwarded.incrementAndGet();
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        local.start();
        try {
            ObjectProvider<RestClient.Builder> builders = mock(ObjectProvider.class);
            when(builders.getObject()).thenReturn(RestClient.builder());
            var provider = new OpenRouterProviderMetadata(builders, ClientHttpRequestFactoryBuilder.detect(),
                    HttpClientSettings.defaults().withRedirects(HttpRedirects.FOLLOW), applicationName());
            var client = provider.buildRestClient(integration(), "test-key");

            // Use an absolute local URI to exercise the real transport without contacting OpenRouter.
            assertThatThrownBy(() -> client.get().uri("http://127.0.0.1:" + local.getAddress().getPort() + "/redirect")
                    .retrieve().body(String.class)).hasMessage("OpenRouter redirects are not allowed");
            assertThat(forwarded).hasValue(0);
        } finally {
            local.stop(0);
        }
    }

    /** The OpenRouter settings migration version. */
    private static final int OPENROUTER_MIGRATION_VERSION = 56;

    /** Highest migration version available on this checkout below the OpenRouter migration. */
    private static final int BEFORE_OPENROUTER_MIGRATION_VERSION = 55;

    @Test
    void migrationAddsDefaultsWithoutChangingExistingProviderCredentials() throws Exception {
        String url = "jdbc:h2:mem:openrouter-upgrade;DB_CLOSE_DELAY=-1";
        var flyway = Flyway.configure().dataSource(url, "sa", "")
                .locations("classpath:db/migration/h2");
        flyway.target(BEFORE_OPENROUTER_MIGRATION_VERSION+"").load().migrate();
        try (var connection = DriverManager.getConnection(url, "sa", "");
             var statement = connection.createStatement()) {
            statement.execute("""
                    INSERT INTO ai_integrations (name, provider_type, api_url, api_key, model, created_at, updated_at)
                    VALUES ('Existing', 'openai', 'https://proxy.example', 'old-ciphertext', 'old-model', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                    """);
            flyway.target(String.valueOf(OPENROUTER_MIGRATION_VERSION)).load().migrate();
            try (var row = statement.executeQuery("SELECT * FROM ai_integrations WHERE name = 'Existing'")) {
                assertThat(row.next()).isTrue();
                assertThat(row.getString("provider_type")).isEqualTo("openai");
                assertThat(row.getString("api_url")).isEqualTo("https://proxy.example");
                assertThat(row.getString("api_key")).isEqualTo("old-ciphertext");
                assertThat(row.getString("model")).isEqualTo("old-model");
                assertThat(row.getString("openrouter_region")).isEqualTo("GLOBAL");
                assertThat(row.getString("openrouter_data_collection")).isEqualTo("DENY");
                assertThat(row.getBoolean("openrouter_zdr")).isFalse();
            }
        }
        flyway.target(String.valueOf(OPENROUTER_MIGRATION_VERSION)).load().validate();
        assertThat(flyway.load().migrate().migrationsExecuted).isZero();
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 2, 3, 4, 5, 6, 7})
    void migrationPreservesPartialSettingsAndSupportsSqlReplay(int existingColumns) throws Exception {
        String url = "jdbc:h2:mem:openrouter-partial-" + existingColumns + ";DB_CLOSE_DELAY=-1";
        var flyway = Flyway.configure().dataSource(url, "sa", "")
                .locations("classpath:db/migration/h2");
        flyway.target(BEFORE_OPENROUTER_MIGRATION_VERSION+"").load().migrate();
        try (var connection = DriverManager.getConnection(url, "sa", "");
             var statement = connection.createStatement()) {
            if ((existingColumns & 1) != 0) {
                statement.execute("ALTER TABLE ai_integrations ADD COLUMN openrouter_region VARCHAR(16) DEFAULT 'GLOBAL' NOT NULL");
            }
            if ((existingColumns & 2) != 0) {
                statement.execute("ALTER TABLE ai_integrations ADD COLUMN openrouter_data_collection VARCHAR(16) DEFAULT 'DENY' NOT NULL");
            }
            if ((existingColumns & 4) != 0) {
                statement.execute("ALTER TABLE ai_integrations ADD COLUMN openrouter_zdr BOOLEAN DEFAULT FALSE NOT NULL");
            }
            statement.execute("""
                    INSERT INTO ai_integrations (name, provider_type, api_url, api_key, model, parallel_worker_limit, created_at, updated_at)
                    VALUES ('Existing', 'openai', 'https://proxy.example', 'old-ciphertext', 'old-model', 7, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                    """);
            if ((existingColumns & 1) != 0) {
                statement.execute("UPDATE ai_integrations SET openrouter_region = 'US'");
            }
            if ((existingColumns & 2) != 0) {
                statement.execute("UPDATE ai_integrations SET openrouter_data_collection = 'ALLOW'");
            }
            if ((existingColumns & 4) != 0) {
                statement.execute("UPDATE ai_integrations SET openrouter_zdr = TRUE");
            }

            assertThat(flyway.target(String.valueOf(OPENROUTER_MIGRATION_VERSION)).load().migrate().migrationsExecuted)
                    .isEqualTo(1);
            String migration = Files.readString(Path.of(
                    "src/main/resources/db/migration/h2/V" + OPENROUTER_MIGRATION_VERSION + "__openrouter_settings.sql"));
            for (int replay = 0; replay < 2; replay++) {
                for (String sql : migration.split(";")) {
                    if (!sql.isBlank()) {
                        statement.execute(sql);
                    }
                }
            }
            try (var row = statement.executeQuery("SELECT * FROM ai_integrations WHERE name = 'Existing'")) {
                assertThat(row.next()).isTrue();
                assertThat(row.getString("provider_type")).isEqualTo("openai");
                assertThat(row.getString("api_url")).isEqualTo("https://proxy.example");
                assertThat(row.getString("api_key")).isEqualTo("old-ciphertext");
                assertThat(row.getString("model")).isEqualTo("old-model");
                assertThat(row.getInt("parallel_worker_limit")).isEqualTo(7);
                assertThat(row.getString("openrouter_region")).isEqualTo((existingColumns & 1) != 0 ? "US" : "GLOBAL");
                assertThat(row.getString("openrouter_data_collection")).isEqualTo((existingColumns & 2) != 0 ? "ALLOW" : "DENY");
                assertThat(row.getBoolean("openrouter_zdr")).isEqualTo((existingColumns & 4) != 0);
            }
        }
        flyway.target(String.valueOf(OPENROUTER_MIGRATION_VERSION)).load().validate();
        assertThat(flyway.load().migrate().migrationsExecuted).isZero();
    }

    /** The name falls back to the product name without a generated build info. */
    private static ApplicationName applicationName() {
        return new ApplicationName(new StaticListableBeanFactory().getBeanProvider(BuildProperties.class));
    }

    private static AiIntegration integration() {
        AiIntegration integration = new AiIntegration();
        integration.setProviderType(AiProviderType.OPENROUTER);
        integration.setName("OpenRouter test");
        integration.setModel("author/test-model");
        integration.setApiUrl("https://untrusted.example");
        integration.setApiKey("test-key");
        return integration;
    }
}
