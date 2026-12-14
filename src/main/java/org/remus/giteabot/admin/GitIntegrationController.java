package org.remus.giteabot.admin;

import jakarta.persistence.OptimisticLockException;
import lombok.extern.slf4j.Slf4j;
import org.remus.giteabot.admin.entity.GitIntegration;
import org.remus.giteabot.admin.model.GitConnectionTestResult;
import org.remus.giteabot.repository.model.GitTransport;
import org.remus.giteabot.repository.model.PostReviewAction;
import org.remus.giteabot.repository.model.RepositoryType;
import org.remus.giteabot.repository.model.RepositoryUser;
import org.springframework.http.MediaType;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.util.List;
import java.util.Objects;
import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;

@Slf4j
@Controller
@RequestMapping("/git-integrations")
public class GitIntegrationController {

    private final GitIntegrationService gitIntegrationService;
    private final GiteaSshSetupService giteaSshSetupService;
    private final RepositoryPlatformFactory repositoryPlatformFactory;
    private final GitConnectionTestService gitConnectionTestService;
    private final MessageSource messageSource;

    public GitIntegrationController(GitIntegrationService gitIntegrationService,
                                    GiteaSshSetupService giteaSshSetupService,
                                    RepositoryPlatformFactory repositoryPlatformFactory,
                                    GitConnectionTestService gitConnectionTestService,
                                    MessageSource messageSource) {
        this.gitIntegrationService = gitIntegrationService;
        this.giteaSshSetupService = giteaSshSetupService;
        this.repositoryPlatformFactory = repositoryPlatformFactory;
        this.gitConnectionTestService = gitConnectionTestService;
        this.messageSource = messageSource;
    }

    @GetMapping
    public String list(Model model) {
        List<GitIntegration> integrations = gitIntegrationService.findAll();
        model.addAttribute("integrations", integrations);
        model.addAttribute("gitUsernames", repositoryPlatformFactory.findCachedUsernames(integrations));
        model.addAttribute("activeNav", "git-integrations");
        return "git-integrations/list";
    }

    @GetMapping("/new")
    public String newForm(Model model) {
        model.addAttribute("integration", new GitIntegration());
        model.addAttribute("providerTypes", RepositoryType.values());
        model.addAttribute("transportTypes", GitTransport.values());
        model.addAttribute("postReviewActions", PostReviewAction.values());
        model.addAttribute("sshEncryptionEnabled", gitIntegrationService.isEncryptionEnabled());
        model.addAttribute("activeNav", "git-integrations");
        return "git-integrations/form";
    }

    @GetMapping("/{id}/edit")
    public String editForm(@PathVariable Long id, Model model, RedirectAttributes redirectAttributes) {
        return gitIntegrationService.findById(id)
                .map(integration -> {
                    model.addAttribute("integration", integration);
                    model.addAttribute("providerTypes", RepositoryType.values());
                    model.addAttribute("transportTypes", GitTransport.values());
                    model.addAttribute("postReviewActions", PostReviewAction.values());
                    model.addAttribute("sshEncryptionEnabled", gitIntegrationService.isEncryptionEnabled());
                    model.addAttribute("activeNav", "git-integrations");
                    return "git-integrations/form";
                })
                .orElseGet(() -> {
                    redirectAttributes.addFlashAttribute("error", messageSource.getMessage("flash.gitNotFound", null, LocaleContextHolder.getLocale()));
                    return "redirect:/git-integrations";
                });
    }

    /** Shows host fingerprints without changing local or remote configuration. */
    @GetMapping("/{id}/ssh/setup")
    public String previewSshSetup(@PathVariable Long id, Model model, RedirectAttributes redirectAttributes) {
        try {
            model.addAttribute("preview", giteaSshSetupService.preview(id));
            model.addAttribute("activeNav", "git-integrations");
            return "git-integrations/ssh-setup";
        } catch (Exception e) {
            log.error("Failed to preview SSH setup for Git Integration {}", id);
            redirectAttributes.addFlashAttribute("error", messageSource.getMessage(
                    "flash.saveFailed", new Object[]{"SSH host-key preview failed"}, LocaleContextHolder.getLocale()));
            return "redirect:/git-integrations/" + id + "/edit";
        }
    }

    /** Generates and registers a key after explicit trusted-fingerprint confirmation. */
    @PostMapping("/{id}/ssh/setup")
    public String confirmSshSetup(@PathVariable Long id, @RequestParam String confirmation,
                                  @RequestParam(required = false, defaultValue = "false") boolean confirmed,
                                  @RequestParam Long lockVersion,
                                  RedirectAttributes redirectAttributes) {
        try {
            giteaSshSetupService.setup(id, lockVersion, confirmation, confirmed);
            redirectAttributes.addFlashAttribute("success", messageSource.getMessage(
                    "flash.gitSshSetup", null, LocaleContextHolder.getLocale()));
        } catch (OptimisticLockException | OptimisticLockingFailureException e) {
            log.warn("Rejected stale SSH setup for Git Integration {}: {}", id, e.getMessage());
            addStaleVersionError(redirectAttributes);
        } catch (Exception e) {
            log.error("Failed to configure SSH for Git Integration {}", id);
            redirectAttributes.addFlashAttribute("error", messageSource.getMessage(
                    "flash.saveFailed", new Object[]{"SSH setup failed; verify the saved configuration and host fingerprints before retrying"}, LocaleContextHolder.getLocale()));
        }
        return "redirect:/git-integrations/" + id + "/edit";
    }

    /**
     * Tests the connection with the values currently in the form, without saving them, and
     * reports the account the token authenticates as.
     */
    @PostMapping(value = "/test", produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseBody
    public ConnectionTestResponse testConnection(@ModelAttribute GitIntegration integration,
                                                 @RequestParam(required = false) String token,
                                                 @RequestParam(required = false, defaultValue = "false") boolean clearToken,
                                                 @RequestParam(required = false) String testOrganization) {
        GitConnectionTestResult result = gitConnectionTestService.test(integration, token, clearToken, testOrganization);
        String message = messageSource.getMessage(result.messageKey(), result.messageArgs().toArray(),
                LocaleContextHolder.getLocale());
        return ConnectionTestResponse.of(result, message);
    }

    /**
     * JSON answer of {@link #testConnection}. {@code organizationRequired} asks the form for an Azure DevOps
     * organization the URL does not name; {@code email} is {@code null} when the token may not read it.
     * {@code webBaseUrl} is the address the bot publishes its links on, {@code null} unless the test
     * succeeded.
     */
    public record ConnectionTestResponse(boolean success, boolean organizationRequired, String message,
                                         String detail, String username, String displayName, String email,
                                         String webBaseUrl) {

        static ConnectionTestResponse of(GitConnectionTestResult result, String message) {
            RepositoryUser user = result.user();
            if (user == null) {
                return new ConnectionTestResponse(false, result.organizationRequired(), message, result.detail(),
                        null, null, null, null);
            }
            String email = RepositoryUser.FALLBACK_EMAIL.equals(user.email()) ? null : user.email();
            return new ConnectionTestResponse(true, false, message, result.detail(),
                    user.username(), user.displayName(), email, result.webBaseUrl());
        }
    }

    @PostMapping("/save")
    public String save(@ModelAttribute GitIntegration integration,
                       @RequestParam(required = false) String token,
                       @RequestParam(required = false, defaultValue = "false") boolean clearToken,
                       @RequestParam(required = false) String sshPrivateKey,
                       @RequestParam(required = false) String sshKnownHosts,
                       @RequestParam(required = false, defaultValue = "false") boolean clearSshCredentials,
                       RedirectAttributes redirectAttributes) {
        try {
            // The token form field is a one-way write: only override when a new
            // token is provided. Blank means "keep the stored token" and the
            // explicit Clear button requests removal - both resolved in the
            // service so the kept ciphertext is never re-encrypted.
            if (token != null && !token.isBlank()) {
                integration.setToken(token);
            }
            // SSH credentials follow the same one-way rule and are cleared by
            // the service whenever the transport leaves SSH.
            if (integration.getTransport() == GitTransport.SSH) {
                if (sshPrivateKey != null && !sshPrivateKey.isBlank()) {
                    integration.setSshPrivateKey(sshPrivateKey);
                }
                if (sshKnownHosts != null && !sshKnownHosts.isBlank()) {
                    integration.setSshKnownHosts(sshKnownHosts);
                }
            } else {
                integration.setSshPrivateKey(null);
                integration.setSshKnownHosts(null);
            }
            GitIntegration existing = integration.getId() == null ? null
                    : gitIntegrationService.findById(integration.getId()).orElse(null);
            if (existing != null && existing.hasManagedSshKeyTracking()) {
                boolean endpointChanged = existing.getProviderType() != integration.getProviderType()
                        || !Objects.equals(existing.getUrl(), integration.getUrl());
                boolean tokenChanged = clearToken || token != null && !token.isBlank();
                boolean privateKeyChanged = integration.getSshPrivateKey() != null
                        && !integration.getSshPrivateKey().isBlank();
                boolean pendingCleanup = existing.getTransport() != GitTransport.SSH
                        || existing.getSshRemoteKeyId() == null
                        || existing.getSshPrivateKey() == null || existing.getSshPrivateKey().isBlank();
                boolean cleanup = pendingCleanup || endpointChanged || tokenChanged || privateKeyChanged
                        || clearSshCredentials || integration.getTransport() != GitTransport.SSH;
                if (cleanup) {
                    // Managed keys cannot be reused after removal. Manual-key edits do not enter this path.
                    if (privateKeyChanged && !endpointChanged && !clearSshCredentials
                            && (integration.getSshKnownHosts() == null || integration.getSshKnownHosts().isBlank())) {
                        integration.setSshKnownHosts(existing.getSshKnownHosts());
                    }
                    gitIntegrationService.validateSave(integration, clearToken, true);
                    GitIntegration pending = gitIntegrationService.prepareManagedSshKeyRemoval(
                            existing.getId(), integration.getLockVersion());
                    String replacementToken = !endpointChanged && !clearToken ? token : null;
                    GitIntegration cleaned = removeManagedKey(pending, replacementToken, redirectAttributes);
                    if (cleaned == null) {
                        return "redirect:/git-integrations";
                    }
                    integration.setLockVersion(cleaned.getLockVersion());
                    clearSshCredentials = true;
                }
            }
            GitIntegration saved = gitIntegrationService.save(integration, clearToken, clearSshCredentials);
            resolveAccount(saved);
            redirectAttributes.addFlashAttribute("success", messageSource.getMessage("flash.gitSaved", null, LocaleContextHolder.getLocale()));
        } catch (OptimisticLockException | OptimisticLockingFailureException e) {
            log.warn("Rejected stale save for Git Integration {}: {}", integration.getId(), e.getMessage());
            addStaleVersionError(redirectAttributes);
        } catch (Exception e) {
            log.error("Failed to save Git Integration {}", integration.getId());
            redirectAttributes.addFlashAttribute("error", messageSource.getMessage("flash.saveFailed",
                    new Object[]{"Git integration could not be saved; check the submitted fields and credentials"}, LocaleContextHolder.getLocale()));
        }
        return "redirect:/git-integrations";
    }

    /**
     * Resolves the account the saved integration's token authenticates as, so the list the save
     * redirects to shows it: saving changes the integration, which hides the account resolved
     * before. The integration is saved either way.
     */
    private void resolveAccount(GitIntegration saved) {
        try {
            repositoryPlatformFactory.getPlatform(saved).getUser(null);
        } catch (RuntimeException e) {
            // Like the other failures here, the provider's message stays out of the log, since it
            // may quote the response body.
            log.warn("Saved the Git Integration, but could not resolve the account its token authenticates as ({})",
                    e.getClass().getSimpleName());
        }
    }

    /**
     * Creates a copy of the integration and opens it in edit mode: the stored token and a manually
     * entered SSH key are carried over, so usually only the name needs changing.
     */
    @PostMapping("/{id}/clone")
    public String clone(@PathVariable Long id, RedirectAttributes redirectAttributes) {
        try {
            GitIntegrationService.ClonedGitIntegration clone = gitIntegrationService.cloneIntegration(id);
            redirectAttributes.addFlashAttribute("success", messageSource.getMessage(
                    "flash.gitCloned", null, LocaleContextHolder.getLocale()));
            if (clone.sshSetupRequired()) {
                redirectAttributes.addFlashAttribute("warning", messageSource.getMessage(
                        "flash.gitClonedSshSetupRequired", null, LocaleContextHolder.getLocale()));
            }
            return "redirect:/git-integrations/" + clone.integration().getId() + "/edit";
        } catch (IllegalArgumentException e) {
            redirectAttributes.addFlashAttribute("error", messageSource.getMessage(
                    "flash.gitNotFound", null, LocaleContextHolder.getLocale()));
        } catch (IllegalStateException e) {
            redirectAttributes.addFlashAttribute("error", messageSource.getMessage(
                    "flash.gitCloneDeletionPending", null, LocaleContextHolder.getLocale()));
        } catch (Exception e) {
            // Like the other failures here, the exception's message stays out of the log and the page.
            log.error("Failed to clone Git Integration {} ({})", id, e.getClass().getSimpleName());
            redirectAttributes.addFlashAttribute("error", messageSource.getMessage(
                    "flash.cloneFailed", null, LocaleContextHolder.getLocale()));
        }
        return "redirect:/git-integrations";
    }

    @PostMapping("/{id}/delete")
    public String delete(@PathVariable Long id, RedirectAttributes redirectAttributes) {
        try {
            GitIntegration existing = gitIntegrationService.beginDelete(id).orElse(null);
            if (existing != null && existing.hasManagedSshKeyTracking()) {
                existing = removeManagedKey(existing, null, redirectAttributes);
                if (existing == null) {
                    return "redirect:/git-integrations";
                }
            }
            if (existing != null) {
                gitIntegrationService.completeDelete(id, existing.getLockVersion());
            }
            redirectAttributes.addFlashAttribute("success", messageSource.getMessage("flash.gitDeleted", null, LocaleContextHolder.getLocale()));
        } catch (OptimisticLockException | OptimisticLockingFailureException e) {
            log.warn("Rejected stale deletion of Git Integration {}: {}", id, e.getMessage());
            addStaleVersionError(redirectAttributes);
        } catch (Exception e) {
            log.error("Failed to delete Git Integration {}", id);
            redirectAttributes.addFlashAttribute("error", messageSource.getMessage("flash.deleteFailed",
                    new Object[]{"Git integration could not be deleted; check bot assignments and managed-key cleanup"}, LocaleContextHolder.getLocale()));
        }
        return "redirect:/git-integrations";
    }

    /** Retries fenced deletion with an optional transient same-owner cleanup credential. */
    @PostMapping("/{id}/delete/retry")
    public String retryDelete(@PathVariable Long id, @RequestParam Long lockVersion,
                              @RequestParam(required = false) String replacementToken,
                              RedirectAttributes redirectAttributes) {
        try {
            GitIntegration pending = gitIntegrationService.requireDeletionVersion(id, lockVersion);
            GitIntegration cleaned = removeManagedKey(pending, replacementToken, redirectAttributes);
            if (cleaned != null) {
                gitIntegrationService.completeDelete(id, cleaned.getLockVersion());
                redirectAttributes.addFlashAttribute("success", messageSource.getMessage(
                        "flash.gitDeleted", null, LocaleContextHolder.getLocale()));
            }
        } catch (OptimisticLockException | OptimisticLockingFailureException e) {
            log.warn("Rejected stale deletion retry for Git Integration {}: {}", id, e.getMessage());
            addStaleVersionError(redirectAttributes);
        } catch (Exception e) {
            log.error("Failed to retry deletion for Git Integration {}", id);
            redirectAttributes.addFlashAttribute("error", messageSource.getMessage("flash.deleteFailed",
                    new Object[]{"Reload the integration and verify the cleanup token belongs to the recorded Gitea user"},
                    LocaleContextHolder.getLocale()));
        }
        return "redirect:/git-integrations";
    }

    /** Flash message for a stale optimistic-lock version: reload and retry rather than a generic failure. */
    private void addStaleVersionError(RedirectAttributes redirectAttributes) {
        redirectAttributes.addFlashAttribute("error",
                messageSource.getMessage("flash.staleIntegration", null, LocaleContextHolder.getLocale()));
    }

    private GitIntegration removeManagedKey(GitIntegration integration, String replacementToken,
                                     RedirectAttributes redirectAttributes) {
        GitIntegration cleaned = giteaSshSetupService.removeManagedKey(integration, replacementToken);
        if (cleaned == null) {
            redirectAttributes.addFlashAttribute("error", messageSource.getMessage(
                    "flash.gitSshKeyCleanupFailed", null, LocaleContextHolder.getLocale()));
        }
        return cleaned;
    }
}
