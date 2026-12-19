package org.remus.giteabot.secret;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.remus.giteabot.agent.validation.WorkspaceProperties;
import org.remus.giteabot.prworkflow.e2e.workspace.E2eWorkspaceProperties;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.context.ConfigurationPropertiesAutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Binding tests for {@link SecretProperties}: they pin down the configuration keys the
 * documentation promises, including the environment-variable spelling used in
 * {@code docker-compose.yml}.
 */
class SecretPropertiesTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(
                    ConfigurationPropertiesAutoConfiguration.class))
            .withUserConfiguration(TestConfig.class)
            // a developer or CI runner that has GITEABOT_SECRET_ENV_WHITELIST exported must not
            // change what these tests see - every test below supplies its own configuration
            .withInitializer(context -> context.getEnvironment().getPropertySources()
                    .remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME));

    @Test
    void testEmptyPropertyBindsToEmptyWhitelist() {
        // this is what the ${GITEABOT_SECRET_ENV_WHITELIST:} default in application.properties resolves to
        runner.withPropertyValues("giteabot.secret.env.whitelist=")
                .run(context -> assertThat(context.getBean(SecretProperties.class).getEnv().getWhitelist()).isEmpty());
    }

    @Test
    void testWhitelistBindsFromEnvironmentVariable() {
        runner.withInitializer(context -> context.getEnvironment().getPropertySources().addFirst(
                        new SystemEnvironmentPropertySource("test-systemEnvironment",
                                Map.of("GITEABOT_SECRET_ENV_WHITELIST", "MY_API_TOKEN,CI_DEPLOY_KEY"))))
                .run(context -> assertThat(context.getBean(SecretProperties.class).getEnv().getWhitelist())
                        .containsExactly("MY_API_TOKEN", "CI_DEPLOY_KEY"));
    }

    @Test
    void testConfiguredWhitelistReachesTheEnvSecretSource() {
        runner.withPropertyValues("giteabot.secret.env.whitelist=AI_GIT_BOT_TEST_CONFIGURED")
                .run(context -> {
                    EnvSecretSource source = new EnvSecretSource(context.getBean(SecretProperties.class));

                    // whitelisted but undefined in this JVM: resolves to nothing, but no longer refused
                    assertThat(source.resolve("AI_GIT_BOT_TEST_CONFIGURED")).isEmpty();
                });
    }

    @Test
    void testEmptyPropertyBindsToEmptyFileWhitelist() {
        // this is what the ${GITEABOT_SECRET_FILE_WHITELISTED_PATHS:} default in application.properties resolves to
        runner.withPropertyValues("giteabot.secret.file.whitelisted-paths=")
                .run(context -> assertThat(context.getBean(SecretProperties.class).getFile().getWhitelistedPaths()).isEmpty());
    }

    @Test
    void testFileWhitelistBindsFromProperty() {
        runner.withPropertyValues("giteabot.secret.file.whitelisted-paths=/run/secrets,/etc/bot-secrets")
                .run(context -> assertThat(context.getBean(SecretProperties.class).getFile().getWhitelistedPaths())
                        .containsExactly("/run/secrets", "/etc/bot-secrets"));
    }

    @Test
    @EnabledOnOs({OS.LINUX, OS.MAC})
    void testConfiguredWorkspaceRootsReachTheFileSecretSourceDenyList() {
        runner.withUserConfiguration(FileSecretSourceConfig.class)
                .withPropertyValues(
                        "giteabot.secret.file.whitelisted-paths=/srv",
                        "giteabot.workspaces.dir=/srv/bot-workspaces",
                        "ai-git-bot.e2e.workspace-root=/srv/bot-e2e")
                .run(context -> {
                    FileSecretSource source = context.getBean(FileSecretSource.class);

                    assertThatThrownBy(() -> source.resolve("/srv/bot-workspaces/credentials"))
                            .isInstanceOf(KeyResolveException.class)
                            .hasMessageContaining("never readable");
                    assertThatThrownBy(() -> source.resolve("/srv/bot-e2e/credentials"))
                            .isInstanceOf(KeyResolveException.class)
                            .hasMessageContaining("never readable");
                });
    }

    @Configuration
    @EnableConfigurationProperties(SecretProperties.class)
    static class TestConfig {
    }

    @Configuration
    @EnableConfigurationProperties({WorkspaceProperties.class, E2eWorkspaceProperties.class})
    @Import(FileSecretSource.class)
    static class FileSecretSourceConfig {
    }
}
