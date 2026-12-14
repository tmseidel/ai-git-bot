package org.remus.giteabot.admin.entity;

import org.junit.jupiter.api.Test;
import org.remus.giteabot.EntityCopyFixture;
import org.remus.giteabot.repository.model.GitTransport;

import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

/** {@link GitIntegration#copy}: a new column must either be copied or be excluded below on purpose. */
class GitIntegrationTest {

    @Test
    void copy_keepsAManuallyEnteredSshKey() {
        GitIntegration source = EntityCopyFixture.fillEveryField(new GitIntegration(),
                Map.of("transport", GitTransport.SSH));
        source.setSshRemoteKeyId(null);
        source.setSshRemoteKeyOwnerId(null);
        source.setSshRemoteKeyTitle(null);

        GitIntegration copy = source.copy();

        EntityCopyFixture.assertCopiedExcept(source, copy, Set.of(
                "id", "lockVersion", "deletionPending", "sshCleanupVerified",
                "sshRemoteKeyId", "sshRemoteKeyOwnerId", "sshRemoteKeyTitle",
                "createdAt", "updatedAt"));
        assertFalse(copy.isDeletionPending());
        assertFalse(copy.isSshCleanupVerified());
        assertNull(copy.getLockVersion());
        assertEquals(GitTransport.SSH, copy.getTransport());
    }

    @Test
    void copy_doesNotShareAManagedSshKey() {
        GitIntegration source = new GitIntegration();
        source.setTransport(GitTransport.SSH);
        source.setToken("stored-token-ciphertext");
        source.setSshPrivateKey("stored-key-ciphertext");
        source.setSshKnownHosts("known-hosts");
        source.setSshRemoteKeyId(12L);
        source.setSshRemoteKeyOwnerId(3L);
        source.setSshRemoteKeyTitle("bot-key");

        GitIntegration copy = source.copy();

        // The managed key is revoked with the source, so the copy falls back to HTTP with the token.
        assertEquals(GitTransport.HTTP, copy.getTransport());
        assertNull(copy.getSshPrivateKey());
        assertNull(copy.getSshKnownHosts());
        assertEquals("stored-token-ciphertext", copy.getToken());
        assertFalse(copy.hasManagedSshKeyTracking());
    }

    @Test
    void copy_ofAPendingSetupMarkerOnHttp_staysOnHttp() {
        GitIntegration source = new GitIntegration();
        source.setTransport(GitTransport.HTTP);
        source.setSshRemoteKeyTitle("pending-marker");

        assertEquals(GitTransport.HTTP, source.copy().getTransport());
    }
}
