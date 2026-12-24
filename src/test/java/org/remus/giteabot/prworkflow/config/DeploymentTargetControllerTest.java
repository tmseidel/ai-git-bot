package org.remus.giteabot.prworkflow.config;

import org.junit.jupiter.api.Test;
import org.remus.giteabot.config.PublicUrl;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.ui.ExtendedModelMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class DeploymentTargetControllerTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withInitializer(context -> context.getBeanFactory()
                    .registerSingleton("deploymentTargetService", mock(DeploymentTargetService.class)))
            .withBean(PublicUrl.class)
            .withBean(DeploymentTargetController.class);

    @Test
    void callbackUrlPatternUsesAppPublicUrl() {
        assertCallbackUrlPattern(contextRunner.withPropertyValues("app.public-url=https://bot.example.com/"),
                "https://bot.example.com/api/workflow-callback/{runId}/{secret}");
    }

    @Test
    void callbackUrlPatternShowsPlaceholderWithoutPublicUrl() {
        assertCallbackUrlPattern(contextRunner,
                "{publicBaseUrl}/api/workflow-callback/{runId}/{secret}");
    }

    private void assertCallbackUrlPattern(ApplicationContextRunner runner, String expected) {
        runner.run(context -> {
            ExtendedModelMap model = new ExtendedModelMap();
            context.getBean(DeploymentTargetController.class).newForm(model);
            assertThat(model.get("callbackUrlPattern")).isEqualTo(expected);
        });
    }
}
