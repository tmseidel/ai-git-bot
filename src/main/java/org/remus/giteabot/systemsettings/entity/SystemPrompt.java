package org.remus.giteabot.systemsettings.entity;

import jakarta.persistence.*;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.Instant;

@Data
@NoArgsConstructor
@Entity
@Table(name = "system_prompts")
public class SystemPrompt {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, unique = true)
    private String name;

    @Column(nullable = false, columnDefinition = "TEXT")
    private String reviewSystemPrompt;

    @Column(nullable = false, columnDefinition = "TEXT")
    private String reviewAgentSystemPrompt;

    @Column(nullable = false, columnDefinition = "TEXT")
    private String issueAgentSystemPrompt;

    @Column(nullable = false, columnDefinition = "TEXT")
    private String writerAgentSystemPrompt;

    @Column(nullable = false, columnDefinition = "TEXT")
    private String e2ePlannerSystemPrompt;

    @Column(nullable = false, columnDefinition = "TEXT")
    private String e2eAuthorSystemPrompt;

    @Column(nullable = false, columnDefinition = "TEXT")
    private String e2eRunnerSystemPrompt;

    @Column(nullable = false, columnDefinition = "TEXT")
    private String unitTestAuthorSystemPrompt;

    @Column(nullable = false, columnDefinition = "TEXT")
    private String readmeSyncSystemPrompt;

    @Column(nullable = false, columnDefinition = "TEXT")
    private String i18nCoverageSystemPrompt;

    @Column(nullable = false)
    private boolean defaultEntry = false;

    @Column(nullable = false, updatable = false)
    private Instant createdAt;

    @Column(nullable = false)
    private Instant updatedAt;

    /**
     * Returns an unsaved copy of this entry under the same name, with every prompt text. Left out
     * are the identity ({@code id}, timestamps) and the default flag: there is only one default
     * entry, so a copy is always a custom one.
     */
    public SystemPrompt copy() {
        SystemPrompt copy = new SystemPrompt();
        copy.setName(name);
        copy.setReviewSystemPrompt(reviewSystemPrompt);
        copy.setReviewAgentSystemPrompt(reviewAgentSystemPrompt);
        copy.setIssueAgentSystemPrompt(issueAgentSystemPrompt);
        copy.setWriterAgentSystemPrompt(writerAgentSystemPrompt);
        copy.setE2ePlannerSystemPrompt(e2ePlannerSystemPrompt);
        copy.setE2eAuthorSystemPrompt(e2eAuthorSystemPrompt);
        copy.setE2eRunnerSystemPrompt(e2eRunnerSystemPrompt);
        copy.setUnitTestAuthorSystemPrompt(unitTestAuthorSystemPrompt);
        copy.setReadmeSyncSystemPrompt(readmeSyncSystemPrompt);
        copy.setI18nCoverageSystemPrompt(i18nCoverageSystemPrompt);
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
