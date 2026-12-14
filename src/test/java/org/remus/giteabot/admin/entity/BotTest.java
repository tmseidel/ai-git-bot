package org.remus.giteabot.admin.entity;

import org.junit.jupiter.api.Test;
import org.remus.giteabot.EntityCopyFixture;

import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

/** {@link Bot#copy}: a new column must either be copied or be excluded below on purpose. */
class BotTest {

    @Test
    void copy_keepsTheConfigurationButNotTheWebhookOrActivity() {
        Bot source = EntityCopyFixture.fillEveryField(new Bot(), Map.of());

        Bot copy = source.copy();

        EntityCopyFixture.assertCopiedExcept(source, copy, Set.of(
                "id", "enabled", "webhookSecret", "webhookSigningSecret",
                "webhookCallCount", "aiTokensSent", "aiTokensReceived",
                "lastWebhookAt", "lastAiCallAt", "lastErrorMessage", "lastErrorAt",
                "createdAt", "updatedAt"));
        assertSame(source.getAiIntegration(), copy.getAiIntegration());
        assertFalse(copy.isEnabled());
        assertNull(copy.getWebhookSecret());
        assertNull(copy.getWebhookSigningSecret());
        assertEquals(0, copy.getWebhookCallCount());
        assertNull(copy.getLastErrorMessage());
    }

    @Test
    void copy_isDisabledEvenWhenTheSourceIsEnabled() {
        Bot source = new Bot();
        source.setEnabled(true);

        assertFalse(source.copy().isEnabled());
    }
}
