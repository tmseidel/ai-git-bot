package org.remus.giteabot.admin;

import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.remus.giteabot.admin.entity.GitIntegration;
import org.remus.giteabot.repository.model.GitTransport;
import org.remus.giteabot.repository.model.RepositoryType;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.remus.giteabot.repository.model.PostReviewAction;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class GitIntegrationServiceTest {

    @Mock
    private GitIntegrationRepository gitIntegrationRepository;

    @Mock
    private EncryptionService encryptionService;

    @Mock
    private BotRepository botRepository;

    @Mock private EntityManager entityManager;

    @InjectMocks
    private GitIntegrationService gitIntegrationService;

    private static GitIntegration integration(long id, RepositoryType type, String url) {
        GitIntegration integration = new GitIntegration();
        integration.setId(id);
        integration.setProviderType(type);
        integration.setUrl(url);
        return integration;
    }

    @Test
    void findIdsOnSameHost_returnsEveryIntegrationOfTheSameProviderAndUrl() {
        GitIntegration review = integration(1L, RepositoryType.GITEA, "http://localhost:3000");
        when(gitIntegrationRepository.findById(1L)).thenReturn(Optional.of(review));
        when(gitIntegrationRepository.findAll()).thenReturn(List.of(review,
                integration(2L, RepositoryType.BITBUCKET, "https://bitbucket.org"),
                integration(17L, RepositoryType.GITEA, "HTTP://LOCALHOST:3000/"),
                integration(18L, RepositoryType.GITEA, "http://localhost:3001"),
                integration(19L, RepositoryType.GITHUB, "http://localhost:3000")));

        assertEquals(Set.of(1L, 17L), gitIntegrationService.findIdsOnSameHost(1L));
    }

    @Test
    void findIdsOnSameHost_isEmptyForAnUnknownIntegration() {
        when(gitIntegrationRepository.findById(5L)).thenReturn(Optional.empty());

        assertTrue(gitIntegrationService.findIdsOnSameHost(5L).isEmpty());
        assertTrue(gitIntegrationService.findIdsOnSameHost(null).isEmpty());
    }

    @Test
    void save_encryptsToken() {
        GitIntegration integration = new GitIntegration();
        integration.setProviderType(RepositoryType.GITEA);
        integration.setToken("plain-token");
        when(encryptionService.encrypt("plain-token")).thenReturn("encrypted-value");
        when(gitIntegrationRepository.saveAndFlush(any(GitIntegration.class))).thenAnswer(invocation -> invocation.getArgument(0));

        GitIntegration result = gitIntegrationService.save(integration, false);

        assertEquals("encrypted-value", result.getToken());
        verify(encryptionService).encrypt("plain-token");
    }

    @Test
    void save_trimsUrl() {
        GitIntegration integration = new GitIntegration();
        integration.setProviderType(RepositoryType.GITEA);
        integration.setUrl(" https://gitea.example.com \n");
        when(gitIntegrationRepository.saveAndFlush(any(GitIntegration.class))).thenAnswer(invocation -> invocation.getArgument(0));

        GitIntegration result = gitIntegrationService.save(integration, false);

        assertEquals("https://gitea.example.com", result.getUrl());
    }

    @Test
    void validateSave_rejectsKnownHostsWithoutSingleEndpoint() {
        GitIntegration integration =
                sshIntegration("|1|abcdefghijklmnop|qrstuvwxyz012345 ssh-ed25519 AAAA");
        when(encryptionService.isEncryptionEnabled()).thenReturn(true);
        when(encryptionService.encrypt("token")).thenReturn("encrypted");

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> gitIntegrationService.validateSave(integration, false, false));
        assertTrue(ex.getMessage().contains("known_hosts"));
    }

    @Test
    void validateSave_acceptsSingleEndpointKnownHosts() {
        GitIntegration integration =
                sshIntegration("[gitea.example.com]:2222 ssh-ed25519 AQID\n");
        when(encryptionService.isEncryptionEnabled()).thenReturn(true);
        when(encryptionService.encrypt("token")).thenReturn("encrypted");

        assertDoesNotThrow(() -> gitIntegrationService.validateSave(integration, false, false));
    }

    @Test
    void validateSave_acceptsEncryptedTokenUpToStorageLimit() {
        // Encrypted Bitbucket tokens (~190 chars plaintext) exceed the former 255-char column.
        GitIntegration integration = bitbucketIntegration();
        when(encryptionService.encrypt("bb-token")).thenReturn("e".repeat(1000));

        assertDoesNotThrow(() -> gitIntegrationService.validateSave(integration, false, false));
    }

    @Test
    void validateSave_rejectsEncryptedTokenAboveStorageLimit() {
        GitIntegration integration = bitbucketIntegration();
        when(encryptionService.encrypt("bb-token")).thenReturn("e".repeat(1001));

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> gitIntegrationService.validateSave(integration, false, false));
        assertEquals("API token exceeds the storage limit", ex.getMessage());
    }

    private GitIntegration bitbucketIntegration() {
        GitIntegration integration = new GitIntegration();
        integration.setName("bitbucket");
        integration.setProviderType(RepositoryType.BITBUCKET);
        integration.setToken("bb-token");
        return integration;
    }

    private GitIntegration sshIntegration(String knownHosts) {
        GitIntegration integration = new GitIntegration();
        integration.setName("gitea");
        integration.setProviderType(RepositoryType.GITEA);
        integration.setUrl("https://gitea.example.com");
        integration.setTransport(GitTransport.SSH);
        integration.setToken("token");
        integration.setSshPrivateKey("private");
        integration.setSshKnownHosts(knownHosts);
        return integration;
    }

    @Test
    void save_blankTokenOnUpdate_keepsStoredTokenWithoutReEncrypting() {
        GitIntegration integration = new GitIntegration();
        integration.setId(7L);
        integration.setLockVersion(0L);
        integration.setProviderType(RepositoryType.GITEA);
        integration.setToken("");
        GitIntegration existing = new GitIntegration();
        existing.setToken("stored-encrypted-token");
        existing.setLockVersion(0L);
        when(gitIntegrationRepository.findByIdForUpdate(7L)).thenReturn(Optional.of(existing));
        when(gitIntegrationRepository.saveAndFlush(any(GitIntegration.class))).thenAnswer(invocation -> invocation.getArgument(0));

        GitIntegration result = gitIntegrationService.save(integration, false);

        assertEquals("stored-encrypted-token", result.getToken());
        verify(encryptionService, never()).encrypt(anyString());
    }

    @Test
    void save_onUpdate_appliesTheSubmittedFullCloneSetting() {
        GitIntegration integration = new GitIntegration();
        integration.setId(7L);
        integration.setLockVersion(0L);
        integration.setProviderType(RepositoryType.GITEA);
        integration.setFullClone(true);
        GitIntegration existing = new GitIntegration();
        existing.setLockVersion(0L);
        when(gitIntegrationRepository.findByIdForUpdate(7L)).thenReturn(Optional.of(existing));
        when(gitIntegrationRepository.saveAndFlush(any(GitIntegration.class))).thenAnswer(invocation -> invocation.getArgument(0));

        assertTrue(gitIntegrationService.save(integration, false).isFullClone());

        integration.setFullClone(false);
        assertFalse(gitIntegrationService.save(integration, false).isFullClone());
    }

    @Test
    void save_clearToken_removesStoredToken() {
        GitIntegration integration = new GitIntegration();
        integration.setId(7L);
        integration.setLockVersion(0L);
        integration.setProviderType(RepositoryType.GITEA);
        integration.setToken("");
        GitIntegration existing = new GitIntegration();
        existing.setLockVersion(0L);
        existing.setToken("stored-token");
        when(gitIntegrationRepository.findByIdForUpdate(7L)).thenReturn(Optional.of(existing));
        when(gitIntegrationRepository.saveAndFlush(any(GitIntegration.class))).thenAnswer(invocation -> invocation.getArgument(0));

        GitIntegration result = gitIntegrationService.save(integration, true);

        assertNull(result.getToken());
        verify(encryptionService, never()).encrypt(anyString());
    }

    @Test
    void save_nullToken_staysNull() {
        GitIntegration integration = new GitIntegration();
        integration.setProviderType(RepositoryType.GITEA);
        integration.setToken(null);
        when(gitIntegrationRepository.saveAndFlush(any(GitIntegration.class))).thenAnswer(invocation -> invocation.getArgument(0));

        GitIntegration result = gitIntegrationService.save(integration, false);

        assertNull(result.getToken());
        verify(encryptionService, never()).encrypt(anyString());
    }

    @Test
    void save_sshTransport_encryptsPrivateKey() {
        GitIntegration integration = new GitIntegration();
        integration.setProviderType(RepositoryType.GITEA);
        integration.setTransport(GitTransport.SSH);
        integration.setToken("plain-token");
        integration.setSshPrivateKey("plain-private-key");
        integration.setSshKnownHosts("gitea.example.com ssh-ed25519 host-key");
        when(encryptionService.isEncryptionEnabled()).thenReturn(true);
        when(encryptionService.encrypt("plain-token")).thenReturn("encrypted-token");
        when(encryptionService.encrypt("plain-private-key")).thenReturn("encrypted-private-key");
        when(gitIntegrationRepository.saveAndFlush(any(GitIntegration.class))).thenAnswer(invocation -> invocation.getArgument(0));

        GitIntegration result = gitIntegrationService.save(integration, false, false);

        assertEquals("encrypted-private-key", result.getSshPrivateKey());
        assertEquals("gitea.example.com ssh-ed25519 host-key", result.getSshKnownHosts());
        verify(encryptionService).encrypt("plain-private-key");
    }

    @Test
    void save_httpTransport_ignoresSubmittedSshCredentials() {
        GitIntegration integration = new GitIntegration();
        integration.setProviderType(RepositoryType.GITEA);
        integration.setTransport(GitTransport.HTTP);
        integration.setSshPrivateKey("hidden-private-key");
        integration.setSshKnownHosts("hidden-host-key");
        when(gitIntegrationRepository.saveAndFlush(any(GitIntegration.class))).thenAnswer(invocation -> invocation.getArgument(0));

        GitIntegration result = gitIntegrationService.save(integration, false, false);

        assertNull(result.getSshPrivateKey());
        assertNull(result.getSshKnownHosts());
        verify(encryptionService, never()).encrypt(anyString());
    }

    @Test
    void save_blankSshFieldsOnUpdate_keepsStoredValuesWithoutReEncrypting() {
        GitIntegration integration = new GitIntegration();
        integration.setId(7L);
        integration.setLockVersion(0L);
        integration.setProviderType(RepositoryType.GITEA);
        integration.setTransport(GitTransport.SSH);
        integration.setSshPrivateKey("");
        integration.setSshKnownHosts("");
        GitIntegration existing = new GitIntegration();
        existing.setSshPrivateKey("stored-encrypted-private-key");
        existing.setSshKnownHosts("stored-host-key");
        existing.setToken("stored-encrypted-token");
        when(encryptionService.isEncryptionEnabled()).thenReturn(true);
        existing.setLockVersion(0L);
        when(gitIntegrationRepository.findByIdForUpdate(7L)).thenReturn(Optional.of(existing));
        when(gitIntegrationRepository.saveAndFlush(any(GitIntegration.class))).thenAnswer(invocation -> invocation.getArgument(0));

        GitIntegration result = gitIntegrationService.save(integration, false, false);

        assertEquals("stored-encrypted-private-key", result.getSshPrivateKey());
        assertEquals("stored-host-key", result.getSshKnownHosts());
        assertEquals("stored-encrypted-token", result.getToken());
        verify(encryptionService, never()).encrypt(anyString());
    }

    @Test
    void save_sshTransportWithoutCredentials_rejectsIntegration() {
        GitIntegration integration = new GitIntegration();
        integration.setProviderType(RepositoryType.GITEA);
        integration.setTransport(GitTransport.SSH);
        integration.setToken("plain-token");
        when(encryptionService.isEncryptionEnabled()).thenReturn(true);

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> gitIntegrationService.save(integration, false, false));

        assertEquals("SSH private key and known_hosts are required for SSH transport", error.getMessage());
        verify(gitIntegrationRepository, never()).saveAndFlush(any());
    }

    @Test
    void save_replacingPrivateKeyWithoutKnownHosts_keepsStoredTrust() {
        GitIntegration integration = new GitIntegration();
        integration.setId(7L);
        integration.setLockVersion(0L);
        integration.setProviderType(RepositoryType.GITEA);
        integration.setUrl("https://gitea.example.com");
        integration.setTransport(GitTransport.SSH);
        integration.setToken("");
        integration.setSshPrivateKey("new-private-key");
        integration.setSshKnownHosts("");
        GitIntegration existing = new GitIntegration();
        existing.setId(7L);
        existing.setUrl("https://gitea.example.com");
        existing.setTransport(GitTransport.SSH);
        existing.setSshPrivateKey("stored-encrypted-private-key");
        existing.setSshKnownHosts("stored-host-key");
        existing.setToken("stored-encrypted-token");
        when(encryptionService.isEncryptionEnabled()).thenReturn(true);
        existing.setLockVersion(0L);
        when(gitIntegrationRepository.findByIdForUpdate(7L)).thenReturn(Optional.of(existing));
        when(encryptionService.encrypt("new-private-key")).thenReturn("encrypted-new-private-key");
        when(gitIntegrationRepository.saveAndFlush(any())).thenAnswer(invocation -> invocation.getArgument(0));

        GitIntegration result = gitIntegrationService.save(integration, false, false);

        assertEquals(GitTransport.SSH, result.getTransport());
        assertEquals("encrypted-new-private-key", result.getSshPrivateKey());
        assertEquals("stored-host-key", result.getSshKnownHosts());
        assertEquals("stored-encrypted-token", result.getToken());
        verify(encryptionService).encrypt("new-private-key");
        verify(encryptionService, never()).encrypt("stored-encrypted-token");
    }

    @Test
    void save_keyRotationCannotReuseClearedOrMissingKnownHosts() {
        GitIntegration integration = new GitIntegration();
        integration.setId(7L);
        integration.setLockVersion(0L);
        integration.setTransport(GitTransport.SSH);
        integration.setSshPrivateKey("new-private-key");
        GitIntegration existing = new GitIntegration();
        existing.setTransport(GitTransport.SSH);
        existing.setSshPrivateKey("stored-encrypted-private-key");
        existing.setSshKnownHosts("stored-host-key");
        existing.setToken("stored-encrypted-token");
        when(encryptionService.isEncryptionEnabled()).thenReturn(true);
        existing.setLockVersion(0L);
        when(gitIntegrationRepository.findByIdForUpdate(7L)).thenReturn(Optional.of(existing));

        assertThrows(IllegalArgumentException.class,
                () -> gitIntegrationService.save(integration, false, true));
        assertEquals("stored-host-key", existing.getSshKnownHosts());
        assertEquals("stored-encrypted-private-key", existing.getSshPrivateKey());

        existing.setSshKnownHosts(null);
        assertThrows(IllegalArgumentException.class,
                () -> gitIntegrationService.save(integration, false, false));
        assertEquals("stored-encrypted-private-key", existing.getSshPrivateKey());
        verify(encryptionService, never()).encrypt(anyString());
        verify(gitIntegrationRepository, never()).saveAndFlush(any());
    }

    @Test
    void save_changedSshEndpoint_requiresNewTrustAndKeepsPrivateKey() {
        GitIntegration existing = new GitIntegration();
        existing.setId(7L);
        existing.setUrl("https://old.example.com");
        existing.setTransport(GitTransport.SSH);
        existing.setToken("stored-token");
        existing.setSshPrivateKey("stored-encrypted-key");
        existing.setSshKnownHosts("old-host-key");
        GitIntegration input = new GitIntegration();
        input.setId(7L);
        input.setLockVersion(0L);
        input.setUrl("https://new.example.com");
        input.setTransport(GitTransport.SSH);
        existing.setLockVersion(0L);
        when(gitIntegrationRepository.findByIdForUpdate(7L)).thenReturn(Optional.of(existing));

        assertThrows(IllegalArgumentException.class,
                () -> gitIntegrationService.save(input, false, false));
        input.setToken("new-token");
        when(encryptionService.isEncryptionEnabled()).thenReturn(true);
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> gitIntegrationService.save(input, false, false));
        assertTrue(error.getMessage().contains("known_hosts"));
        assertEquals("https://old.example.com", existing.getUrl());
        assertEquals(GitTransport.SSH, existing.getTransport());
        assertEquals("stored-encrypted-key", existing.getSshPrivateKey());
        assertEquals("old-host-key", existing.getSshKnownHosts());
        verify(gitIntegrationRepository, never()).saveAndFlush(any());

        input.setSshKnownHosts("new.example.com ssh-ed25519 verified-key");
        when(encryptionService.encrypt("new-token")).thenReturn("encrypted-new-token");
        when(gitIntegrationRepository.saveAndFlush(any())).thenAnswer(invocation -> invocation.getArgument(0));
        GitIntegration result = gitIntegrationService.save(input, false, false);

        assertEquals(GitTransport.SSH, result.getTransport());
        assertEquals("https://new.example.com", result.getUrl());
        assertEquals("stored-encrypted-key", result.getSshPrivateKey());
        assertEquals(input.getSshKnownHosts(), result.getSshKnownHosts());
        verify(encryptionService, never()).encrypt("stored-encrypted-key");
    }

    @Test
    void save_changedEndpointRequiresNewToken() {
        GitIntegration integration = new GitIntegration();
        integration.setId(7L);
        integration.setLockVersion(0L);
        integration.setProviderType(RepositoryType.GITEA);
        integration.setUrl("https://new-gitea.example.com");
        GitIntegration existing = new GitIntegration();
        existing.setProviderType(RepositoryType.GITEA);
        existing.setUrl("https://old-gitea.example.com");
        existing.setToken("stored-token");
        existing.setLockVersion(0L);
        when(gitIntegrationRepository.findByIdForUpdate(7L)).thenReturn(Optional.of(existing));

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> gitIntegrationService.save(integration, false));

        assertEquals("A new API token is required when changing the provider or URL", error.getMessage());
        verify(gitIntegrationRepository, never()).saveAndFlush(any());
    }

    @Test
    void save_sshTransportWithoutEncryption_rejectsPrivateKey() {
        GitIntegration integration = new GitIntegration();
        integration.setProviderType(RepositoryType.GITEA);
        integration.setTransport(GitTransport.SSH);
        integration.setToken("plain-token");
        integration.setSshPrivateKey("plain-private-key");
        integration.setSshKnownHosts("gitea.example.com ssh-ed25519 host-key");
        when(encryptionService.isEncryptionEnabled()).thenReturn(false);

        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> gitIntegrationService.save(integration, false, false));

        assertEquals("SSH private keys require APP_ENCRYPTION_KEY", error.getMessage());
        verify(gitIntegrationRepository, never()).saveAndFlush(any());
    }

    @Test
    void save_nonGiteaProvider_rejectsSshTransport() {
        GitIntegration integration = new GitIntegration();
        integration.setProviderType(RepositoryType.GITHUB);
        integration.setTransport(GitTransport.SSH);
        integration.setToken("plain-token");
        integration.setSshPrivateKey("plain-private-key");
        integration.setSshKnownHosts("github.com ssh-ed25519 host-key");
        when(encryptionService.isEncryptionEnabled()).thenReturn(true);

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> gitIntegrationService.save(integration, false, false));

        assertEquals("SSH transport is currently supported for Gitea integrations only", error.getMessage());
        verify(gitIntegrationRepository, never()).saveAndFlush(any());
    }

    @Test
    void save_sshTransportWithoutApiToken_rejectsIntegration() {
        GitIntegration integration = new GitIntegration();
        integration.setProviderType(RepositoryType.GITEA);
        integration.setTransport(GitTransport.SSH);
        integration.setSshPrivateKey("plain-private-key");
        integration.setSshKnownHosts("gitea.example.com ssh-ed25519 host-key");
        when(encryptionService.isEncryptionEnabled()).thenReturn(true);

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> gitIntegrationService.save(integration, false, false));

        assertEquals("API token is required for SSH transport", error.getMessage());
        verify(gitIntegrationRepository, never()).saveAndFlush(any());
    }

    @Test
    void save_githubProvider_setsDefaultUrl() {
        GitIntegration integration = new GitIntegration();
        integration.setProviderType(RepositoryType.GITHUB);
        integration.setToken("gh-token");
        when(encryptionService.encrypt("gh-token")).thenReturn("encrypted");
        when(gitIntegrationRepository.saveAndFlush(any(GitIntegration.class))).thenAnswer(invocation -> invocation.getArgument(0));

        GitIntegration result = gitIntegrationService.save(integration, false);

        assertEquals("https://github.com", result.getUrl());
    }

    @Test
    void save_bitbucketProvider_setsDefaultUrl() {
        GitIntegration integration = new GitIntegration();
        integration.setProviderType(RepositoryType.BITBUCKET);
        integration.setToken("bb-token");
        when(encryptionService.encrypt("bb-token")).thenReturn("encrypted");
        when(gitIntegrationRepository.saveAndFlush(any(GitIntegration.class))).thenAnswer(invocation -> invocation.getArgument(0));

        GitIntegration result = gitIntegrationService.save(integration, false);

        assertEquals("https://bitbucket.org", result.getUrl());
    }

    @Test
    void decryptToken_callsDecrypt() {
        GitIntegration integration = new GitIntegration();
        integration.setToken("encrypted-value");
        when(encryptionService.decrypt("encrypted-value")).thenReturn("plain-token");

        String result = gitIntegrationService.decryptToken(integration);

        assertEquals("plain-token", result);
        verify(encryptionService).decrypt("encrypted-value");
    }

    @Test
    void decryptToken_nullToken_returnsNull() {
        GitIntegration integration = new GitIntegration();
        integration.setToken(null);

        String result = gitIntegrationService.decryptToken(integration);

        assertNull(result);
        verify(encryptionService, never()).decrypt(anyString());
    }

    @Test
    void decryptSshPrivateKey_callsDecrypt() {
        GitIntegration integration = new GitIntegration();
        integration.setSshPrivateKey("encrypted-private-key");
        when(encryptionService.decrypt("encrypted-private-key")).thenReturn("plain-private-key");

        assertEquals("plain-private-key", gitIntegrationService.decryptSshPrivateKey(integration));
        verify(encryptionService).decrypt("encrypted-private-key");
    }

    @Test
    void decryptSshPrivateKey_nullKey_returnsNull() {
        GitIntegration integration = new GitIntegration();
        integration.setSshPrivateKey(null);

        assertNull(gitIntegrationService.decryptSshPrivateKey(integration));
        verify(encryptionService, never()).decrypt(anyString());
    }

    @Test
    void deleteById_missingIntegrationIsIdempotent() {
        gitIntegrationService.deleteById(1L);

        verify(gitIntegrationRepository).findByIdForUpdate(1L);
        verify(gitIntegrationRepository, never()).delete(any());
    }

    @Test
    void entityToString_redactsSecrets() {
        GitIntegration integration = new GitIntegration();
        integration.setToken("secret-token");
        integration.setSshPrivateKey("secret-private-key");
        integration.setSshKnownHosts("secret-host-key");

        String toString = integration.toString();

        assertFalse(toString.contains("secret-token"));
        assertFalse(toString.contains("secret-private-key"));
        assertFalse(toString.contains("secret-host-key"));
    }

    @Test
    void managedKey_stagesRetainTrackingUntilExplicitFinish() {
        GitIntegration integration = new GitIntegration();
        integration.setTransport(GitTransport.SSH);
        integration.setToken("stored-token");
        integration.setSshPrivateKey("stored-key");
        integration.setSshKnownHosts("stored-hosts");
        integration.setSshRemoteKeyId(42L);
        integration.setSshRemoteKeyOwnerId(17L);
        integration.setSshRemoteKeyTitle("title");
        integration.setLockVersion(0L);
        when(gitIntegrationRepository.findByIdForUpdate(7L)).thenReturn(Optional.of(integration));
        when(gitIntegrationRepository.saveAndFlush(any())).thenAnswer(call -> call.getArgument(0));

        GitIntegration pending = gitIntegrationService.prepareManagedSshKeyRemoval(7L, 0L);
        assertEquals(GitTransport.HTTP, pending.getTransport());
        assertNull(pending.getSshPrivateKey());
        assertNull(pending.getSshKnownHosts());
        assertEquals("stored-token", pending.getToken());
        assertEquals(42L, pending.getSshRemoteKeyId());
        assertEquals(17L, pending.getSshRemoteKeyOwnerId());
        assertEquals("title", pending.getSshRemoteKeyTitle());
        assertTrue(pending.hasManagedSshKeyTracking());
        assertFalse(gitIntegrationService.finishManagedSshKeyRemoval(7L, 0L).hasManagedSshKeyTracking());
    }

    @Test
    void managedKey_creationMarkerPrecedesEncryptedSshConfiguration() {
        GitIntegration integration = new GitIntegration();
        integration.setLockVersion(0L);
        when(gitIntegrationRepository.findByIdForUpdate(7L)).thenReturn(Optional.of(integration));
        when(gitIntegrationRepository.saveAndFlush(any())).thenAnswer(call -> call.getArgument(0));
        GitIntegration marker = gitIntegrationService.prepareManagedSshKeyCreation(7L, 0L, 17L, "title");
        assertEquals(GitTransport.HTTP, marker.getTransport());
        assertNull(marker.getSshRemoteKeyId());
        assertTrue(marker.hasManagedSshKeyTracking());
        when(encryptionService.isEncryptionEnabled()).thenReturn(true);
        when(encryptionService.encrypt("private")).thenReturn("encrypted-private");
        GitIntegration configured = gitIntegrationService.configureGeneratedSsh(7L, 0L, "private", "hosts", 42L, 17L, "title");
        assertEquals(GitTransport.SSH, configured.getTransport());
        assertEquals("encrypted-private", configured.getSshPrivateKey());
        assertEquals(42L, configured.getSshRemoteKeyId());
    }

    @Test
    void managedKey_trackingCannotBeOverwrittenByFormInput() {
        GitIntegration input = new GitIntegration();
        input.setSshRemoteKeyId(42L);
        input.setSshRemoteKeyOwnerId(17L);
        input.setSshRemoteKeyTitle("forged");
        when(gitIntegrationRepository.saveAndFlush(any())).thenAnswer(call -> call.getArgument(0));
        assertFalse(gitIntegrationService.save(input, false).hasManagedSshKeyTracking());
    }

    @Test
    void managedKey_directSaveOrDeleteCannotDiscardTracking() {
        GitIntegration existing = new GitIntegration();
        existing.setSshRemoteKeyTitle("recovery-marker");
        existing.setLockVersion(0L);
        when(gitIntegrationRepository.findByIdForUpdate(7L)).thenReturn(Optional.of(existing));
        when(gitIntegrationRepository.saveAndFlush(any())).thenAnswer(call -> call.getArgument(0));
        GitIntegration input = new GitIntegration();
        input.setId(7L);
        input.setLockVersion(0L);
        assertThrows(IllegalStateException.class, () -> gitIntegrationService.save(input, false));
        verify(gitIntegrationRepository, never()).saveAndFlush(any());
        assertThrows(IllegalStateException.class, () -> gitIntegrationService.deleteById(7L));
        assertTrue(existing.hasManagedSshKeyTracking());
        verify(gitIntegrationRepository, never()).delete(any());
    }

    @Test
    void validateDelete_rejectsAssignedIntegration() {
        when(botRepository.existsByGitIntegrationId(7L)).thenReturn(true);
        assertThrows(IllegalStateException.class, () -> gitIntegrationService.validateDelete(7L));
        verify(gitIntegrationRepository, never()).deleteById(anyLong());
    }

    @Test
    void trackingPredicate_includesEveryPartialMarker() {
        GitIntegration integration = new GitIntegration();
        assertFalse(integration.hasManagedSshKeyTracking());
        integration.setSshRemoteKeyId(42L);
        assertTrue(integration.hasManagedSshKeyTracking());
        integration.setSshRemoteKeyId(null);
        integration.setSshRemoteKeyOwnerId(17L);
        assertTrue(integration.hasManagedSshKeyTracking());
        integration.setSshRemoteKeyOwnerId(null);
        integration.setSshRemoteKeyTitle("title");
        assertTrue(integration.hasManagedSshKeyTracking());
    }

    @Test
    void cloneIntegration_copiesTheCredentialsOfAManuallyEnteredSshKey() {
        GitIntegration source = new GitIntegration();
        source.setId(7L);
        source.setName("Gitea");
        source.setProviderType(RepositoryType.GITEA);
        source.setUrl("https://gitea.example.com");
        source.setTransport(GitTransport.SSH);
        source.setToken("stored-token-ciphertext");
        source.setSshPrivateKey("stored-key-ciphertext");
        source.setSshKnownHosts("|1|abcdefghijklmnop|qrstuvwxyz012345 ssh-ed25519 AAAA");
        source.setPostReviewAction(PostReviewAction.APPROVE);
        source.setFullClone(true);
        when(gitIntegrationRepository.findById(7L)).thenReturn(Optional.of(source));
        when(gitIntegrationRepository.saveAndFlush(any(GitIntegration.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        GitIntegrationService.ClonedGitIntegration result = gitIntegrationService.cloneIntegration(7L);
        GitIntegration clone = result.integration();

        assertNotSame(source, clone);
        assertNull(clone.getId());
        assertEquals("Copy of Gitea", clone.getName());
        assertEquals(RepositoryType.GITEA, clone.getProviderType());
        assertEquals("https://gitea.example.com", clone.getUrl());
        assertEquals(PostReviewAction.APPROVE, clone.getPostReviewAction());
        assertTrue(clone.isFullClone());
        assertEquals("stored-token-ciphertext", clone.getToken());
        assertEquals(GitTransport.SSH, clone.getTransport());
        assertEquals("stored-key-ciphertext", clone.getSshPrivateKey());
        assertEquals(source.getSshKnownHosts(), clone.getSshKnownHosts());
        assertFalse(result.sshSetupRequired());
        assertFalse(clone.isDeletionPending());
        assertNull(clone.getLockVersion());
        verify(encryptionService, never()).encrypt(anyString());
    }

    @Test
    void cloneIntegration_doesNotShareAManagedSshKey() {
        GitIntegration source = new GitIntegration();
        source.setId(7L);
        source.setName("Gitea");
        source.setProviderType(RepositoryType.GITEA);
        source.setUrl("https://gitea.example.com");
        source.setTransport(GitTransport.SSH);
        source.setToken("stored-token-ciphertext");
        source.setSshPrivateKey("stored-key-ciphertext");
        source.setSshKnownHosts("|1|abcdefghijklmnop|qrstuvwxyz012345 ssh-ed25519 AAAA");
        source.setSshRemoteKeyId(12L);
        source.setSshRemoteKeyOwnerId(3L);
        source.setSshRemoteKeyTitle("bot-key");
        source.setSshCleanupVerified(true);
        when(gitIntegrationRepository.findById(7L)).thenReturn(Optional.of(source));
        when(gitIntegrationRepository.saveAndFlush(any(GitIntegration.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        GitIntegrationService.ClonedGitIntegration result = gitIntegrationService.cloneIntegration(7L);
        GitIntegration clone = result.integration();

        // The managed key is revoked with the source, so the copy falls back to HTTP with the token.
        assertEquals(GitTransport.HTTP, clone.getTransport());
        assertNull(clone.getSshPrivateKey());
        assertNull(clone.getSshKnownHosts());
        assertEquals("stored-token-ciphertext", clone.getToken());
        assertFalse(clone.hasManagedSshKeyTracking());
        assertFalse(clone.isSshCleanupVerified());
        assertTrue(result.sshSetupRequired());
    }

    @Test
    void cloneIntegration_ofAPendingSetupMarkerOnHttp_needsNoSshSetup() {
        GitIntegration source = new GitIntegration();
        source.setId(7L);
        source.setName("Gitea");
        source.setTransport(GitTransport.HTTP);
        source.setSshRemoteKeyTitle("pending-marker");
        when(gitIntegrationRepository.findById(7L)).thenReturn(Optional.of(source));
        when(gitIntegrationRepository.saveAndFlush(any(GitIntegration.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        assertFalse(gitIntegrationService.cloneIntegration(7L).sshSetupRequired());
    }

    @Test
    void cloneIntegration_disambiguatesTheCopyName() {
        GitIntegration source = new GitIntegration();
        source.setId(7L);
        source.setName("Gitea");
        when(gitIntegrationRepository.findById(7L)).thenReturn(Optional.of(source));
        when(gitIntegrationRepository.existsByName("Copy of Gitea")).thenReturn(true);
        when(gitIntegrationRepository.saveAndFlush(any(GitIntegration.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        GitIntegration clone = gitIntegrationService.cloneIntegration(7L).integration();

        assertEquals("Copy of Gitea (2)", clone.getName());
    }

    @Test
    void cloneIntegration_refusesAnIntegrationBeingDeleted() {
        GitIntegration source = new GitIntegration();
        source.setId(7L);
        source.setDeletionPending(true);
        when(gitIntegrationRepository.findById(7L)).thenReturn(Optional.of(source));

        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> gitIntegrationService.cloneIntegration(7L));

        assertTrue(ex.getMessage().contains("deletion is pending"));
        verify(gitIntegrationRepository, never()).saveAndFlush(any(GitIntegration.class));
    }

    @Test
    void cloneIntegration_unknownId_throws() {
        when(gitIntegrationRepository.findById(404L)).thenReturn(Optional.empty());

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> gitIntegrationService.cloneIntegration(404L));

        assertTrue(ex.getMessage().contains("not found"));
    }
}
