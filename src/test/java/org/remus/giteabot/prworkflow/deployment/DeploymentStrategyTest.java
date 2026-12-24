package org.remus.giteabot.prworkflow.deployment;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.remus.giteabot.prworkflow.config.entity.DeploymentTarget;

import static org.assertj.core.api.Assertions.assertThat;

class DeploymentStrategyTest {

    private final DeploymentStrategy ciAction = new CiActionTriggerStrategy(null);

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"inputs\":{\"callback_url\":\"{callbackUrl}\"}}",
            "{\"inputs\":{\"upload_url\":\"{reportUploadUrl}\"}}"
    })
    void needsPublicUrl_whenTheConfigUsesABotUrl(String configJson) {
        assertThat(ciAction.needsPublicUrl(target(configJson))).isTrue();
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"{}", "{\"inputs\":{\"pr\":\"{prNumber}\"}}"})
    void needsNoPublicUrl_whenTheConfigUsesNoBotUrl(String configJson) {
        assertThat(ciAction.needsPublicUrl(target(configJson))).isFalse();
    }

    @Test
    void webhookAlwaysNeedsPublicUrl() {
        assertThat(new WebhookTriggerStrategy().needsPublicUrl(target("{}"))).isTrue();
    }

    private static DeploymentTarget target(String configJson) {
        DeploymentTarget target = new DeploymentTarget();
        target.setConfigJson(configJson);
        return target;
    }
}
