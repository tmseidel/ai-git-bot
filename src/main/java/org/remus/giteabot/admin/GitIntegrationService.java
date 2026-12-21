package org.remus.giteabot.admin;

import jakarta.persistence.OptimisticLockException;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.remus.giteabot.admin.entity.GitIntegration;
import org.remus.giteabot.repository.model.GitTransport;
import org.remus.giteabot.repository.model.RepositoryType;
import org.remus.giteabot.repository.model.SshEndpoint;
import org.remus.giteabot.util.TextSupport;
import org.remus.giteabot.util.CopyNames;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

@Slf4j
@Service
@Transactional
@RequiredArgsConstructor
public class GitIntegrationService {

    private final GitIntegrationRepository gitIntegrationRepository;
    private final EncryptionService encryptionService;
    private final BotRepository botRepository;
    private final EntityManager entityManager;

    @Transactional(readOnly = true)
    public List<GitIntegration> findAll() {
        return gitIntegrationRepository.findAll();
    }

    @Transactional(readOnly = true)
    public Optional<GitIntegration> findById(Long id) {
        return gitIntegrationRepository.findById(id);
    }

    /** The Git integration named {@code name}, e.g. resolved from a stored workflow run. */
    @Transactional(readOnly = true)
    public Optional<GitIntegration> findByName(String name) {
        return name == null || name.isBlank() ? Optional.empty() : gitIntegrationRepository.findByName(name);
    }

    /**
     * The ids of every Git integration that talks to the same Git host as integration
     * {@code integrationId} — the same provider and the same URL (compared without case and
     * trailing slashes) — including that integration itself. Several integrations of one host are
     * different accounts, e.g. a review bot and a coding bot on the same Gitea; their pull requests
     * and published reviews are the same. Empty when the integration does not exist.
     */
    @Transactional(readOnly = true)
    public Set<Long> findIdsOnSameHost(Long integrationId) {
        GitIntegration integration = integrationId == null ? null
                : gitIntegrationRepository.findById(integrationId).orElse(null);
        if (integration == null) {
            return Set.of();
        }
        Set<Long> ids = new LinkedHashSet<>();
        ids.add(integration.getId());
        String host = hostKey(integration.getUrl());
        if (host.isEmpty()) {
            return Set.copyOf(ids);
        }
        for (GitIntegration candidate : gitIntegrationRepository.findAll()) {
            if (candidate.getProviderType() == integration.getProviderType()
                    && host.equals(hostKey(candidate.getUrl()))) {
                ids.add(candidate.getId());
            }
        }
        return Set.copyOf(ids);
    }

    private static String hostKey(String url) {
        String key = TextSupport.nullToEmpty(url).trim().toLowerCase(Locale.ROOT);
        while (key.endsWith("/")) {
            key = key.substring(0, key.length() - 1);
        }
        return key;
    }

    /**
     * Saves a Git integration, resolving the token from the form input.
     *
     * <p>The token field is a one-way write: the stored value is never echoed
     * back into the form. A blank field therefore means "keep the stored
     * value", while {@code clearToken} requests explicit removal (the Clear
     * button in the UI). Re-encrypting the kept ciphertext would corrupt the
     * token, so only freshly provided plaintext tokens are encrypted.</p>
     */
    public GitIntegration save(GitIntegration integration, boolean clearToken) {
        return save(integration, clearToken, false);
    }

    /**
     * Saves a Git integration including one-way SSH credential inputs.
     *
     * <p>SSH private keys and {@code known_hosts} follow the same one-way rule
     * as the token: blank fields keep the stored values, and only freshly
     * provided private keys are encrypted. Switching away from SSH transport
     * always clears both stored SSH credentials, no matter which clear flags
     * the caller supplied.</p>
     */
    public GitIntegration save(GitIntegration integration, boolean clearToken, boolean clearSshCredentials) {
        if (entityManager.contains(integration)) {
            entityManager.detach(integration);
        }
        applyProviderDefaults(integration);
        if (integration.getTransport() == null) {
            integration.setTransport(GitTransport.HTTP);
        }
        GitIntegration existing = integration.getId() == null ? null
                : requireActiveVersion(integration.getId(), integration.getLockVersion());
        validate(integration, existing, clearToken, clearSshCredentials);

        if (existing != null && existing.hasManagedSshKeyTracking()
                && (integration.getTransport() != GitTransport.SSH || clearSshCredentials || clearToken
                    || !TextSupport.isBlank(integration.getToken())
                            || !TextSupport.isBlank(integration.getSshPrivateKey())
                    || endpointChanged(existing, integration))) {
            throw new IllegalStateException("Remove the managed SSH key before changing its credentials");
        }

        GitIntegration current = existing == null ? new GitIntegration() : existing;
        current.setName(integration.getName());
        current.setProviderType(integration.getProviderType());
        current.setUrl(integration.getUrl());
        current.setTransport(integration.getTransport());
        current.setFullClone(integration.isFullClone());

        String token = integration.getToken();
        if (token != null && !token.isBlank()) {
            current.setToken(encryptionService.encrypt(token));
        } else if (clearToken) {
            current.setToken(null);
        }

        if (integration.getTransport() != GitTransport.SSH) {
            current.setSshPrivateKey(null);
            current.setSshKnownHosts(null);
            return gitIntegrationRepository.saveAndFlush(current);
        }

        String privateKey = integration.getSshPrivateKey();
        if (privateKey != null && !privateKey.isBlank()) {
            current.setSshPrivateKey(encryptionService.encrypt(privateKey));
        } else if (clearSshCredentials) {
            current.setSshPrivateKey(null);
        }

        String knownHosts = integration.getSshKnownHosts();
        if (knownHosts != null && !knownHosts.isBlank()) {
            current.setSshKnownHosts(knownHosts);
        } else if (clearSshCredentials) {
            current.setSshKnownHosts(null);
        }

        return gitIntegrationRepository.saveAndFlush(current);
    }

    /**
     * Persists a {@link GitIntegration#copy() copy} of the given integration under a free
     * {@code "Copy of …"} name, so a variant can be created without retyping the form. The
     * caller opens the copy in edit mode, where blank credential fields keep the copied ones.
     *
     * @throws IllegalArgumentException if no integration has the given id
     * @throws IllegalStateException    if the source is being deleted
     */
    public ClonedGitIntegration cloneIntegration(Long sourceId) {
        GitIntegration source = gitIntegrationRepository.findById(sourceId)
                .orElseThrow(() -> new IllegalArgumentException("Git Integration not found"));
        if (source.isDeletionPending()) {
            throw new IllegalStateException("Git Integration deletion is pending");
        }
        GitIntegration clone = source.copy();
        clone.setName(CopyNames.unique(source.getName(), gitIntegrationRepository::existsByName));
        // copy() only changes the transport when it leaves out a managed SSH key.
        boolean sshSetupRequired = clone.getTransport() != source.getTransport();
        return new ClonedGitIntegration(gitIntegrationRepository.saveAndFlush(clone), sshSetupRequired);
    }

    /**
     * A saved copy of a Git integration.
     *
     * @param sshSetupRequired whether the source used SSH with a managed key that was not copied,
     *                         so the copy runs on HTTP until its own SSH key is set up
     */
    public record ClonedGitIntegration(GitIntegration integration, boolean sshSetupRequired) { }

    public void deleteById(Long id) {
        beginDelete(id).ifPresent(integration -> completeDelete(id, integration.getLockVersion()));
    }

    /** Commits the deletion fence before remote cleanup; repeated calls may retry it. */
    public Optional<GitIntegration> beginDelete(Long id) {
        return gitIntegrationRepository.findByIdForUpdate(id).map(integration -> {
            entityManager.refresh(integration, LockModeType.PESSIMISTIC_WRITE);
            validateDelete(id);
            integration.setDeletionPending(true);
            integration.setTransport(GitTransport.HTTP);
            integration.setSshPrivateKey(null);
            integration.setSshKnownHosts(null);
            return gitIntegrationRepository.saveAndFlush(integration);
        });
    }

    /** Completes a fenced deletion only after remote tracking has been cleared. */
    public void completeDelete(Long id, Long expectedVersion) {
        gitIntegrationRepository.findByIdForUpdate(id).ifPresent(integration -> {
            entityManager.refresh(integration, LockModeType.PESSIMISTIC_WRITE);
            checkVersion(integration, expectedVersion);
            validateDelete(id);
            if (!integration.isDeletionPending() || integration.hasManagedSshKeyTracking()) {
                throw new IllegalStateException("Git Integration deletion is not ready");
            }
            gitIntegrationRepository.delete(integration);
        });
    }

    /** Rejects deletion before remote cleanup if a bot still uses the integration. */
    @Transactional(readOnly = true)
    public void validateDelete(Long id) {
        if (botRepository.existsByGitIntegrationId(id)) {
            throw new IllegalStateException("Git Integration is still used by a bot");
        }
    }

    /** Validates form input before any irreversible remote cleanup. */
    public void validateSave(GitIntegration integration, boolean clearToken, boolean clearSshCredentials) {
        if (entityManager.contains(integration)) {
            entityManager.detach(integration);
        }
        applyProviderDefaults(integration);
        // Check persistence constraints before revoking a working remote key.
        if (TextSupport.isBlank(integration.getName()) || integration.getName().length() > 255
                || integration.getProviderType() == null || TextSupport.isBlank(integration.getUrl())
                || integration.getUrl().length() > 255) {
            throw new IllegalArgumentException("Invalid Git integration fields");
        }
        if (!TextSupport.isBlank(integration.getToken())
                && encryptionService.encrypt(integration.getToken()).length() > 1000) {
            throw new IllegalArgumentException("API token exceeds the storage limit");
        }
        GitIntegration existing = integration.getId() == null ? null
                : requireActiveVersion(integration.getId(), integration.getLockVersion());
        validate(integration, existing, clearToken, clearSshCredentials);
    }

    /** Commits HTTP-only state while retaining all remote tracking for retryable cleanup. */
    public GitIntegration prepareManagedSshKeyRemoval(Long id, Long expectedVersion) {
        GitIntegration integration = requireActiveVersion(id, expectedVersion);
        // A retry of an already HTTP-only marker must also invalidate older stages.
        if (integration.getTransport() == GitTransport.HTTP
                && integration.getSshPrivateKey() == null && integration.getSshKnownHosts() == null) {
            entityManager.lock(integration, LockModeType.PESSIMISTIC_FORCE_INCREMENT);
        }
        integration.setTransport(GitTransport.HTTP);
        integration.setSshPrivateKey(null);
        integration.setSshKnownHosts(null);
        return gitIntegrationRepository.saveAndFlush(integration);
    }

    /** Clears tracking only after Gitea has confirmed remote removal. */
    public GitIntegration finishManagedSshKeyRemoval(Long id, Long expectedVersion) {
        GitIntegration integration = requireVersion(id, expectedVersion);
        if (integration.getTransport() != GitTransport.HTTP || !TextSupport.isBlank(integration.getSshPrivateKey())) {
            throw new IllegalStateException("Disable SSH before removing its tracking");
        }
        integration.setSshRemoteKeyId(null);
        integration.setSshRemoteKeyOwnerId(null);
        integration.setSshRemoteKeyTitle(null);
        integration.setSshCleanupVerified(false);
        return gitIntegrationRepository.saveAndFlush(integration);
    }

    /** Commits an owner/title recovery marker before sending the registration request. */
    public GitIntegration prepareManagedSshKeyCreation(Long id, Long expectedVersion, Long ownerId, String title) {
        GitIntegration integration = requireActiveVersion(id, expectedVersion);
        if (integration.hasManagedSshKeyTracking()) {
            throw new IllegalStateException("Remove the previous managed SSH key first");
        }
        integration.setTransport(GitTransport.HTTP);
        integration.setSshPrivateKey(null);
        integration.setSshKnownHosts(null);
        integration.setSshRemoteKeyOwnerId(ownerId);
        integration.setSshRemoteKeyTitle(title);
        integration.setSshCleanupVerified(false);
        return gitIntegrationRepository.saveAndFlush(integration);
    }

    /** Cancels only this request's marker when it is known that no POST was dispatched. */
    public void cancelUndispatchedSshCreation(Long id, Long ownerId, String title) {
        gitIntegrationRepository.findByIdForUpdate(id).ifPresent(integration -> {
            entityManager.refresh(integration, LockModeType.PESSIMISTIC_WRITE);
            if (integration.getSshRemoteKeyId() == null && !integration.isSshCleanupVerified()
                    && Objects.equals(ownerId, integration.getSshRemoteKeyOwnerId())
                    && Objects.equals(title, integration.getSshRemoteKeyTitle())) {
                finishManagedSshKeyRemoval(id, integration.getLockVersion());
            }
        });
    }

    /** Checks a cleanup-only deletion retry without changing credentials or lifting the fence. */
    public GitIntegration requireDeletionVersion(Long id, Long expectedVersion) {
        GitIntegration integration = requireVersion(id, expectedVersion);
        if (!integration.isDeletionPending()) {
            throw new IllegalStateException("Git Integration deletion has not started");
        }
        return integration;
    }

    /** Stores generated SSH credentials after successful Gitea registration. */
    public GitIntegration configureGeneratedSsh(Long id, Long expectedVersion, String privateKey, String knownHosts,
                                                Long remoteKeyId, Long ownerId, String title) {
        if (!encryptionService.isEncryptionEnabled()) {
            throw new IllegalStateException("Automatic SSH setup requires APP_ENCRYPTION_KEY");
        }
        GitIntegration integration = requireActiveVersion(id, expectedVersion);
        if (integration.getProviderType() != RepositoryType.GITEA || TextSupport.isBlank(privateKey)
                || TextSupport.isBlank(knownHosts) || remoteKeyId == null || remoteKeyId <= 0
                || !Objects.equals(ownerId, integration.getSshRemoteKeyOwnerId())
                || !Objects.equals(title, integration.getSshRemoteKeyTitle())) {
            throw new IllegalArgumentException("Invalid generated SSH configuration");
        }
        integration.setSshPrivateKey(encryptionService.encrypt(privateKey));
        integration.setSshKnownHosts(knownHosts);
        integration.setSshRemoteKeyId(remoteKeyId);
        integration.setTransport(GitTransport.SSH);
        return gitIntegrationRepository.saveAndFlush(integration);
    }

    /** Checks a browser or committed-stage version against the shared lifecycle row. */
    public GitIntegration requireActiveVersion(Long id, Long expectedVersion) {
        GitIntegration integration = requireVersion(id, expectedVersion);
        if (integration.isDeletionPending()) {
            throw new IllegalStateException("Git Integration deletion is pending");
        }
        return integration;
    }

    /**
     * Serializes a remote mutation and its local completion after a recovery marker has committed.
     * Gitea has no fencing token: releasing this lock during registration lets another node
     * clear the marker before the new key exists. Scans and key generation stay outside it.
     */
    public <T> T withLockedVersion(Long id, Long expectedVersion, Function<GitIntegration, T> operation) {
        return operation.apply(requireVersion(id, expectedVersion));
    }

    private GitIntegration requireVersion(Long id, Long expectedVersion) {
        GitIntegration integration = gitIntegrationRepository.findByIdForUpdate(id)
                .orElseThrow(() -> new IllegalArgumentException("Git Integration not found"));
        // An open-in-view persistence context may already contain a stale instance.
        entityManager.refresh(integration, LockModeType.PESSIMISTIC_WRITE);
        checkVersion(integration, expectedVersion);
        return integration;
    }

    private void checkVersion(GitIntegration integration, Long expectedVersion) {
        if (expectedVersion == null || !Objects.equals(integration.getLockVersion(), expectedVersion)) {
            throw new OptimisticLockException("Git Integration was changed by another request; reload the form");
        }
    }

    public String decryptToken(GitIntegration integration) {
        String token = integration.getToken();
        if (token == null || token.isBlank()) {
            return null;
        }
        return encryptionService.decrypt(token);
    }

    /** Decrypts the stored SSH private key for a Git command. */
    public String decryptSshPrivateKey(GitIntegration integration) {
        String privateKey = integration.getSshPrivateKey();
        if (TextSupport.isBlank(privateKey)) {
            return null;
        }
        return encryptionService.decrypt(privateKey);
    }

    /** Returns whether SSH private keys can be encrypted at rest. */
    @Transactional(readOnly = true)
    public boolean isEncryptionEnabled() {
        return encryptionService.isEncryptionEnabled();
    }

    private void validate(GitIntegration integration, GitIntegration existing,
                          boolean clearToken, boolean clearSshCredentials) {
        boolean duplicate = integration.getId() == null
                ? gitIntegrationRepository.existsByName(integration.getName())
                : gitIntegrationRepository.existsByNameAndIdNot(integration.getName(), integration.getId());
        if (duplicate) {
            throw new IllegalArgumentException("A Git Integration with this name already exists");
        }
        GitTransport transport = integration.getTransport() == null
                ? GitTransport.HTTP : integration.getTransport();
        boolean hasNewPrivateKey = !TextSupport.isBlank(integration.getSshPrivateKey());
        boolean hasNewKnownHosts = !TextSupport.isBlank(integration.getSshKnownHosts());
        boolean endpointChanged = existing != null && endpointChanged(existing, integration);
        if (endpointChanged && TextSupport.isBlank(integration.getToken())) {
            throw new IllegalArgumentException("A new API token is required when changing the provider or URL");
        }
        if (transport != GitTransport.SSH) {
            return;
        }
        if (!encryptionService.isEncryptionEnabled()) {
            throw new IllegalStateException("SSH private keys require APP_ENCRYPTION_KEY");
        }
        if (integration.getProviderType() != RepositoryType.GITEA) {
            throw new IllegalArgumentException("SSH transport is currently supported for Gitea integrations only");
        }
        if (endpointChanged && !hasNewKnownHosts) {
            throw new IllegalArgumentException("New verified known_hosts are required when changing the SSH endpoint");
        }
        String privateKey = hasNewPrivateKey ? integration.getSshPrivateKey()
                : clearSshCredentials || existing == null ? null : existing.getSshPrivateKey();
        String knownHosts = hasNewKnownHosts ? integration.getSshKnownHosts()
                : clearSshCredentials || existing == null ? null : existing.getSshKnownHosts();
        if (TextSupport.isBlank(privateKey) || TextSupport.isBlank(knownHosts)) {
            throw new IllegalArgumentException("SSH private key and known_hosts are required for SSH transport");
        }
        // The SSH clone-URL pin only applies when known_hosts resolves to exactly
        // one endpoint. Reject newly submitted values that cannot be pinned so a
        // malformed, hashed, or multi-endpoint entry can never silently disable
        // the pin. Previously stored values are left untouched.
        if (hasNewKnownHosts && SshEndpoint.fromKnownHosts(integration.getSshKnownHosts()).isEmpty()) {
            throw new IllegalArgumentException(
                    "known_hosts must contain the verified keys of exactly one SSH endpoint "
                            + "(paste the host keys from SSH setup)");
        }
        String token = !TextSupport.isBlank(integration.getToken()) ? integration.getToken()
                : clearToken || existing == null ? null : existing.getToken();
        if (TextSupport.isBlank(token)) {
            throw new IllegalArgumentException("API token is required for SSH transport");
        }
    }

    /**
     * Whether {@code submitted} points at another provider or URL than {@code existing} was saved
     * for. A stored token is never sent to a changed endpoint, so such a change needs a new token.
     */
    static boolean endpointChanged(GitIntegration existing, GitIntegration submitted) {
        return existing.getProviderType() != submitted.getProviderType()
                || !Objects.equals(existing.getUrl(), submitted.getUrl());
    }

    /**
     * Normalizes form input the way a save stores it: trimmed URL, fixed URL for
     * cloud-only providers. The connection test applies it too, so it tests what a save stores.
     */
    void applyProviderDefaults(GitIntegration integration) {
        // A pasted URL often carries a trailing space or newline, which would make every API call fail.
        if (integration.getUrl() != null) {
            integration.setUrl(integration.getUrl().trim());
        }
        if (integration.getProviderType() == RepositoryType.GITHUB) {
            integration.setUrl("https://github.com");
        } else if (integration.getProviderType() == RepositoryType.BITBUCKET) {
            integration.setUrl("https://bitbucket.org");
        }
    }
}
