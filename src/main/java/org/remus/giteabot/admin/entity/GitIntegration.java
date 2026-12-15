package org.remus.giteabot.admin.entity;

import jakarta.persistence.*;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.ToString;
import org.remus.giteabot.repository.model.GitTransport;
import org.remus.giteabot.repository.model.PostReviewAction;
import org.remus.giteabot.repository.model.RepositoryType;

import java.time.Instant;

@Data
@NoArgsConstructor
@Entity
@Table(name = "git_integrations")
public class GitIntegration {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Version
    @Column(nullable = false)
    private Long lockVersion;

    @Column(nullable = false)
    private boolean deletionPending;

    @Column(nullable = false)
    private boolean sshCleanupVerified;

    @Column(nullable = false, unique = true)
    private String name;

    @Column(nullable = false)
    @Enumerated(EnumType.STRING)
    private RepositoryType providerType = RepositoryType.GITEA;

    @Column(nullable = false)
    private String url;

    @Column(length = 1000)
    @ToString.Exclude
    private String token;

    @Column(nullable = false, length = 16)
    @Enumerated(EnumType.STRING)
    private GitTransport transport = GitTransport.HTTP;

    @Column(columnDefinition = "TEXT")
    @ToString.Exclude
    private String sshPrivateKey;

    @Column(columnDefinition = "TEXT")
    @ToString.Exclude
    private String sshKnownHosts;

    @Column
    private Long sshRemoteKeyId;

    @Column
    private Long sshRemoteKeyOwnerId;

    @Column
    private String sshRemoteKeyTitle;

    /** Includes incomplete registration markers so ambiguous failures remain recoverable. */
    public boolean hasManagedSshKeyTracking() {
        return sshRemoteKeyId != null || sshRemoteKeyOwnerId != null || sshRemoteKeyTitle != null;
    }

    @Column(nullable = false)
    @Enumerated(EnumType.STRING)
    private PostReviewAction postReviewAction = PostReviewAction.NONE;

    @Column(nullable = false)
    private boolean fullClone;

    @Column(nullable = false, updatable = false)
    private Instant createdAt;

    @Column(nullable = false)
    private Instant updatedAt;

    /**
     * Returns an unsaved copy of this integration under the same name. The token and a manually
     * entered SSH key are copied as their stored ciphertext and are never decrypted or
     * re-encrypted.
     *
     * <p>Left out are the identity ({@code id}, {@code lockVersion}, timestamps), the deletion
     * state and the managed-SSH-key tracking. A key from the automatic Gitea SSH setup is not
     * copied either: it is registered on the provider for this row alone and is revoked when this
     * row is deleted, set up again or switched to HTTP, which would leave a copy sharing it unable
     * to fetch. Such a copy uses HTTP instead.</p>
     */
    public GitIntegration copy() {
        GitIntegration copy = new GitIntegration();
        copy.setName(name);
        copy.setProviderType(providerType);
        copy.setUrl(url);
        copy.setToken(token);
        copy.setPostReviewAction(postReviewAction);
        copy.setFullClone(fullClone);
        if (hasManagedSshKeyTracking()) {
            copy.setTransport(GitTransport.HTTP);
        } else {
            copy.setTransport(transport);
            copy.setSshPrivateKey(sshPrivateKey);
            copy.setSshKnownHosts(sshKnownHosts);
        }
        return copy;
    }

    @PrePersist
    void prePersist() {
        Instant now = Instant.now();
        if (createdAt == null) {
            createdAt = now;
        }
        updatedAt = now;
    }

    @PreUpdate
    void preUpdate() {
        updatedAt = Instant.now();
    }
}
