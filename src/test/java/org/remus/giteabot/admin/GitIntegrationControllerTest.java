package org.remus.giteabot.admin;

import jakarta.persistence.EntityManager;
import jakarta.persistence.OptimisticLockException;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mockito;
import org.remus.giteabot.admin.entity.GitIntegration;
import org.remus.giteabot.admin.model.GitConnectionTestResult;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.remus.giteabot.repository.RepositoryPlatform;
import org.remus.giteabot.repository.model.GitTransport;
import org.remus.giteabot.repository.model.PostReviewAction;
import org.remus.giteabot.repository.model.RepositoryType;
import org.remus.giteabot.repository.model.RepositoryUser;
import org.remus.giteabot.repository.model.SshEndpoint;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.security.autoconfigure.SecurityAutoConfiguration;
import org.springframework.boot.security.autoconfigure.web.servlet.SecurityFilterAutoConfiguration;
import org.springframework.boot.security.autoconfigure.web.servlet.ServletWebSecurityAutoConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.MessageSource;
import org.springframework.context.annotation.Import;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.client.HttpClientErrorException;

import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.List;

import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.view;

@WebMvcTest(GitIntegrationController.class)
@Import(SecurityConfig.class)
@ImportAutoConfiguration({
        SecurityAutoConfiguration.class,
        ServletWebSecurityAutoConfiguration.class,
        SecurityFilterAutoConfiguration.class
})
@ActiveProfiles("test")
@ExtendWith(OutputCaptureExtension.class)
class GitIntegrationControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private MessageSource messageSource;

    @MockitoBean
    private GitIntegrationService gitIntegrationService;

    @MockitoBean
    private GiteaSshSetupService giteaSshSetupService;

    @MockitoBean
    private AdminUserRepository adminUserRepository;

    @MockitoBean
    private RepositoryPlatformFactory repositoryPlatformFactory;

    @MockitoBean
    private GitConnectionTestService gitConnectionTestService;

    @Test
    void newForm_showsProviderTypes() throws Exception {
        mockMvc.perform(get("/git-integrations/new").with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk())
                .andExpect(view().name("git-integrations/form"))
                .andExpect(content().string(containsString("GITEA")))
                .andExpect(content().string(containsString("GITHUB")))
                .andExpect(content().string(containsString("GITLAB")))
                .andExpect(content().string(containsString("BITBUCKET")));
    }

    @Test
    void newForm_showsGiteaTransportAndSshCredentialFields() throws Exception {
        mockMvc.perform(get("/git-integrations/new").with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("id=\"transport\"")))
                .andExpect(content().string(containsString("value=\"HTTP\"")))
                .andExpect(content().string(containsString("value=\"SSH\"")))
                .andExpect(content().string(containsString("id=\"sshPrivateKey\"")))
                .andExpect(content().string(containsString("id=\"sshKnownHosts\"")))
                .andExpect(content().string(containsString("id=\"fullClone\"")));
    }

    @Test
    void editForm_showsClearButton() throws Exception {
        GitIntegration existing = new GitIntegration();
        existing.setId(7L);
        existing.setLockVersion(3L);
        existing.setName("Existing");
        existing.setProviderType(RepositoryType.GITEA);
        existing.setUrl("https://gitea.example.com");
        existing.setToken("encrypted-token");
        when(gitIntegrationService.findById(7L)).thenReturn(Optional.of(existing));

        mockMvc.perform(get("/git-integrations/7/edit").with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk())
                .andExpect(view().name("git-integrations/form"))
                .andExpect(content().string(containsString("id=\"clearTokenBtn\"")))
                .andExpect(content().string(containsString("name=\"lockVersion\" value=\"3\"")))
                .andExpect(content().string(containsString("id=\"clearToken\"")))
                .andExpect(content().string(containsString("id=\"tokenClearPendingHint\"")));
    }

    @Test
    void editForm_doesNotRenderStoredPrivateKey() throws Exception {
        GitIntegration existing = new GitIntegration();
        existing.setId(7L);
        existing.setName("Existing SSH");
        existing.setProviderType(RepositoryType.GITEA);
        existing.setUrl("https://gitea.example.com");
        existing.setTransport(GitTransport.SSH);
        existing.setSshPrivateKey("encrypted-private-key");
        existing.setSshKnownHosts("stored-host-key");
        when(gitIntegrationService.findById(7L)).thenReturn(Optional.of(existing));

        mockMvc.perform(get("/git-integrations/7/edit").with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("id=\"clearSshCredentialsBtn\"")))
                .andExpect(content().string(Matchers.not(containsString("encrypted-private-key"))))
                .andExpect(content().string(Matchers.not(containsString("stored-host-key"))));
    }

    @Test
    void save_newIntegrationDelegatesToService() throws Exception {
        mockMvc.perform(post("/git-integrations/save")
                        .with(user("admin").roles("ADMIN"))
                        .with(csrf())
                        .param("name", "My Gitea")
                        .param("providerType", "GITEA")
                        .param("url", "https://gitea.example.com")
                        .param("token", "gitea-token")
                        .param("postReviewAction", "NONE"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/git-integrations"));

        verify(gitIntegrationService).save(argThat(integration ->
                        "My Gitea".equals(integration.getName())
                                && RepositoryType.GITEA.equals(integration.getProviderType())
                                && "https://gitea.example.com".equals(integration.getUrl())
                                && "gitea-token".equals(integration.getToken())
                                && PostReviewAction.NONE.equals(integration.getPostReviewAction())
                ),
                eq(false), eq(false));
    }

    @Test
    void save_bindsTheFullCloneSwitch() throws Exception {
        mockMvc.perform(post("/git-integrations/save")
                        .with(user("admin").roles("ADMIN"))
                        .with(csrf())
                        .param("name", "My Gitea")
                        .param("providerType", "GITEA")
                        .param("url", "https://gitea.example.com")
                        .param("token", "gitea-token")
                        .param("postReviewAction", "NONE")
                        .param("fullClone", "true")
                        .param("_fullClone", "on"))
                .andExpect(status().is3xxRedirection());

        verify(gitIntegrationService).save(argThat(GitIntegration::isFullClone), eq(false), eq(false));
    }

    @Test
    void save_resolvesTheAccountSoTheListShowsIt() throws Exception {
        GitIntegration saved = new GitIntegration();
        saved.setId(7L);
        when(gitIntegrationService.save(any(), anyBoolean(), anyBoolean())).thenReturn(saved);
        RepositoryPlatform platform = mock(RepositoryPlatform.class);
        when(repositoryPlatformFactory.getPlatform(saved)).thenReturn(platform);
        when(platform.getUser(null)).thenReturn(new RepositoryUser("1", "ai_bot", null, null, null));

        mockMvc.perform(post("/git-integrations/save")
                        .with(user("admin").roles("ADMIN"))
                        .with(csrf())
                        .param("name", "My Gitea")
                        .param("providerType", "GITEA")
                        .param("url", "https://gitea.example.com")
                        .param("token", "gitea-token")
                        .param("postReviewAction", "NONE"))
                .andExpect(status().is3xxRedirection())
                .andExpect(flash().attributeExists("success"))
                .andExpect(flash().attributeCount(1));

        verify(platform).getUser(null);
    }

    @Test
    void save_succeedsWithoutTheProviderMessageWhenTheTokenIdentifiesNoAccount(CapturedOutput output) throws Exception {
        String sentinel = "test-only-response-token-sentinel";
        GitIntegration saved = new GitIntegration();
        saved.setId(7L);
        when(gitIntegrationService.save(any(), anyBoolean(), anyBoolean())).thenReturn(saved);
        RepositoryPlatform platform = mock(RepositoryPlatform.class);
        when(repositoryPlatformFactory.getPlatform(saved)).thenReturn(platform);
        when(platform.getUser(null)).thenThrow(new IllegalStateException("401 Unauthorized: " + sentinel));

        var result = mockMvc.perform(post("/git-integrations/save")
                        .with(user("admin").roles("ADMIN"))
                        .with(csrf())
                        .param("name", "My Gitea")
                        .param("providerType", "GITEA")
                        .param("url", "https://gitea.example.com")
                        .param("token", "gitea-token")
                        .param("postReviewAction", "NONE"))
                .andExpect(status().is3xxRedirection())
                .andExpect(flash().attributeExists("success"))
                .andExpect(flash().attributeCount(1))
                .andReturn();

        // The integration is saved either way; the provider's message may quote the response body.
        Assertions.assertFalse(result.getFlashMap().toString().contains(sentinel));
        Assertions.assertFalse(output.getAll().contains(sentinel));
    }

    @Test
    void list_showsTheCachedUsernameAndADashOtherwise() throws Exception {
        GitIntegration resolved = new GitIntegration();
        resolved.setId(1L);
        resolved.setName("Resolved");
        resolved.setProviderType(RepositoryType.GITEA);
        GitIntegration unresolved = new GitIntegration();
        unresolved.setId(2L);
        unresolved.setName("Unresolved");
        unresolved.setProviderType(RepositoryType.GITHUB);
        when(gitIntegrationService.findAll()).thenReturn(List.of(resolved, unresolved));
        when(repositoryPlatformFactory.findCachedUsernames(List.of(resolved, unresolved)))
                .thenReturn(Map.of(1L, "ai_bot"));

        mockMvc.perform(get("/git-integrations").with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("ai_bot")))
                .andExpect(content().string(containsString("&mdash;")));
    }

    @Test
    void save_blankTokenForwardsClearFlag() throws Exception {
        mockMvc.perform(post("/git-integrations/save")
                        .with(user("admin").roles("ADMIN"))
                        .with(csrf())
                        .param("id", "7")
                        .param("name", "My Gitea")
                        .param("providerType", "GITEA")
                        .param("url", "https://gitea.example.com")
                        .param("token", "")
                        .param("clearToken", "true")
                        .param("postReviewAction", "NONE"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/git-integrations"));

        verify(gitIntegrationService).save(argThat(integration ->
                        "".equals(integration.getToken()) || integration.getToken() == null),
                eq(true), eq(false));
    }

    @Test
    void save_sshIntegrationForwardsOneWayCredentials() throws Exception {
        mockMvc.perform(post("/git-integrations/save")
                        .with(user("admin").roles("ADMIN"))
                        .with(csrf())
                        .param("id", "7")
                        .param("name", "My Gitea")
                        .param("providerType", "GITEA")
                        .param("url", "https://gitea.example.com")
                        .param("transport", "SSH")
                        .param("token", "gitea-token")
                        .param("sshPrivateKey", "pasted-private-key")
                        .param("sshKnownHosts", "gitea.example.com ssh-ed25519 host-key")
                        .param("postReviewAction", "NONE"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/git-integrations"));

        verify(gitIntegrationService).save(argThat(integration ->
                        GitTransport.SSH.equals(integration.getTransport())
                                && "pasted-private-key".equals(integration.getSshPrivateKey())
                                && "gitea.example.com ssh-ed25519 host-key".equals(integration.getSshKnownHosts())
                ),
                eq(false), eq(false));
    }

    @Test
    void save_keyOnlyRotation_preservesStoredKnownHosts() throws Exception {
        GitIntegrationRepository repository = mock(GitIntegrationRepository.class);
        EncryptionService encryption = mock(EncryptionService.class);
        GitIntegrationService service = new GitIntegrationService(repository, encryption, mock(BotRepository.class),
                mock(EntityManager.class));
        GitIntegration existing = new GitIntegration();
        existing.setId(7L);
        existing.setLockVersion(3L);
        existing.setUrl("https://gitea.example.com");
        existing.setTransport(GitTransport.SSH);
        existing.setToken("stored-token");
        existing.setSshPrivateKey("stored-private-key");
        existing.setSshKnownHosts("gitea.example.com ssh-ed25519 trusted-host-key");
        when(repository.findByIdForUpdate(7L)).thenReturn(Optional.of(existing));
        when(repository.saveAndFlush(any())).thenAnswer(invocation -> invocation.getArgument(0));
        when(encryption.isEncryptionEnabled()).thenReturn(true);
        when(encryption.encrypt("replacement-private-key")).thenReturn("encrypted-replacement-key");
        // Exercise the real credential merge behind the MVC service mock.
        when(gitIntegrationService.save(any(), anyBoolean(), anyBoolean())).thenAnswer(invocation ->
                service.save(invocation.getArgument(0), invocation.getArgument(1), invocation.getArgument(2)));

        mockMvc.perform(post("/git-integrations/save")
                        .param("lockVersion", "3")
                        .with(user("admin").roles("ADMIN"))
                        .with(csrf())
                        .param("id", "7")
                        .param("name", "My Gitea")
                        .param("providerType", "GITEA")
                        .param("url", "https://gitea.example.com")
                        .param("transport", "SSH")
                        .param("token", "")
                        .param("sshPrivateKey", "replacement-private-key")
                        .param("sshKnownHosts", "")
                        .param("postReviewAction", "NONE"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/git-integrations"))
                .andExpect(flash().attributeExists("success"))
                .andExpect(flash().attributeCount(1));

        verify(repository).saveAndFlush(argThat(integration ->
                GitTransport.SSH.equals(integration.getTransport())
                        && "encrypted-replacement-key".equals(integration.getSshPrivateKey())
                        && "gitea.example.com ssh-ed25519 trusted-host-key".equals(integration.getSshKnownHosts())
                        && "stored-token".equals(integration.getToken())));
    }

    @Test
    void save_clearSshCredentialsForwardsClearFlag() throws Exception {
        mockMvc.perform(post("/git-integrations/save")
                        .with(user("admin").roles("ADMIN"))
                        .with(csrf())
                        .param("id", "7")
                        .param("name", "My Gitea")
                        .param("providerType", "GITEA")
                        .param("url", "https://gitea.example.com")
                        .param("clearSshCredentials", "true")
                        .param("postReviewAction", "NONE"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/git-integrations"));

        verify(gitIntegrationService).save(argThat(integration ->
                        GitTransport.HTTP.equals(integration.getTransport())
                                && integration.getSshPrivateKey() == null
                                && integration.getSshKnownHosts() == null
                ),
                eq(false), eq(true));
    }

    @Test
    void save_httpTransport_clearsSubmittedSshCredentials() throws Exception {
        mockMvc.perform(post("/git-integrations/save")
                        .with(user("admin").roles("ADMIN"))
                        .with(csrf())
                        .param("id", "7")
                        .param("name", "My Gitea")
                        .param("providerType", "GITEA")
                        .param("url", "https://gitea.example.com")
                        .param("transport", "HTTP")
                        .param("sshPrivateKey", "pasted-private-key")
                        .param("sshKnownHosts", "gitea.example.com ssh-ed25519 host-key")
                        .param("postReviewAction", "NONE"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/git-integrations"));

        verify(gitIntegrationService).save(argThat(integration ->
                        GitTransport.HTTP.equals(integration.getTransport())
                                && integration.getSshPrivateKey() == null
                                && integration.getSshKnownHosts() == null
                ),
                eq(false), eq(false));
    }

    @Test
    void fencedEditRendersOnlyCleanupRetryAndNeverCredentials() throws Exception {
        GitIntegration integration = managedIntegration();
        integration.setDeletionPending(true);
        when(gitIntegrationService.findById(7L)).thenReturn(Optional.of(integration));
        mockMvc.perform(get("/git-integrations/7/edit").with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("/git-integrations/7/delete/retry")))
                .andExpect(content().string(containsString("name=\"lockVersion\" value=\"3\"")))
                .andExpect(content().string(containsString("name=\"replacementToken\"")))
                .andExpect(content().string(Matchers.not(containsString("/git-integrations/save"))))
                .andExpect(content().string(Matchers.not(containsString("encrypted-key"))))
                .andExpect(content().string(Matchers.not(containsString("stored-token"))))
                .andExpect(content().string(Matchers.not(containsString("function updateFormFields"))));
    }

    @Test
    void deletionRetryRequiresVersionAndCsrf() throws Exception {
        mockMvc.perform(post("/git-integrations/7/delete/retry").with(user("admin").roles("ADMIN"))
                        .param("lockVersion", "3"))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/git-integrations/7/delete/retry").with(user("admin").roles("ADMIN")).with(csrf()))
                .andExpect(status().isBadRequest());
        Mockito.verifyNoInteractions(gitIntegrationService, giteaSshSetupService);
    }

    @Test
    void preview_rendersConfirmationWithoutStoredSecrets() throws Exception {
        GitIntegration integration = managedIntegration();
        var scan = new SshCommandService.HostKeyScan(new SshEndpoint("gitea.example.com", 22),
                "hosts", List.of(new SshCommandService.HostKeyFingerprint("ssh-ed25519", "SHA256:trusted")), "scan");
        when(giteaSshSetupService.preview(7L)).thenReturn(new GiteaSshSetupService.SshSetupPreview(
                integration, "git@gitea.example.com:owner/repo.git", scan));
        mockMvc.perform(get("/git-integrations/7/ssh/setup").with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk()).andExpect(view().name("git-integrations/ssh-setup"))
                .andExpect(content().string(containsString("SHA256:trusted")))
                .andExpect(content().string(containsString("name=\"confirmation\" value=\"scan\"")))
                .andExpect(content().string(containsString("name=\"lockVersion\" value=\"3\"")))
                .andExpect(content().string(Matchers.not(containsString("encrypted-key"))))
                .andExpect(content().string(Matchers.not(containsString("stored-token"))));
    }

    @Test
    void confirm_forwardsExplicitConsentAndRequiresCsrf() throws Exception {
        mockMvc.perform(post("/git-integrations/7/ssh/setup").with(user("admin").roles("ADMIN"))
                        .param("lockVersion", "3").param("confirmation", "scan").param("confirmed", "true"))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/git-integrations/7/ssh/setup").with(user("admin").roles("ADMIN")).with(csrf())
                        .param("lockVersion", "3").param("confirmation", "scan").param("confirmed", "true"))
                .andExpect(redirectedUrl("/git-integrations/7/edit")).andExpect(flash().attributeExists("success"));
        verify(giteaSshSetupService).setup(7L, 3L, "scan", true);
    }

    @Test
    void confirm_requiresBrowserVersion() throws Exception {
        mockMvc.perform(post("/git-integrations/7/ssh/setup").with(user("admin").roles("ADMIN")).with(csrf())
                        .param("confirmation", "scan").param("confirmed", "true"))
                .andExpect(status().isBadRequest());
        Mockito.verifyNoInteractions(giteaSshSetupService);
    }

    @Test
    void confirm_missingConsentDoesNotDefaultToTrue() throws Exception {
        Mockito.doThrow(new IllegalArgumentException("confirmation required"))
                .when(giteaSshSetupService).setup(7L, 3L, "scan", false);
        mockMvc.perform(post("/git-integrations/7/ssh/setup").with(user("admin").roles("ADMIN")).with(csrf())
                        .param("lockVersion", "3").param("confirmation", "scan"))
                .andExpect(redirectedUrl("/git-integrations/7/edit")).andExpect(flash().attributeExists("error"));
    }

    @Test
    void confirm_staleVersionReportsReloadAndRetry() throws Exception {
        Mockito.doThrow(new OptimisticLockException("stale"))
                .when(giteaSshSetupService).setup(7L, 3L, "scan", true);
        var result = mockMvc.perform(post("/git-integrations/7/ssh/setup")
                        .with(user("admin").roles("ADMIN")).with(csrf())
                        .param("lockVersion", "3").param("confirmation", "scan").param("confirmed", "true"))
                .andExpect(redirectedUrl("/git-integrations/7/edit")).andReturn();
        Assertions.assertEquals(
                messageSource.getMessage("flash.staleIntegration", null,
                        LocaleContextHolder.getLocale()),
                result.getFlashMap().get("error"));
    }

    @Test
    void save_staleVersionReportsReloadAndRetry() throws Exception {
        Mockito.doThrow(new OptimisticLockException("stale"))
                .when(gitIntegrationService).save(any(), anyBoolean(), anyBoolean());
        var result = mockMvc.perform(post("/git-integrations/save")
                        .with(user("admin").roles("ADMIN")).with(csrf())
                        .param("id", "7").param("name", "production").param("providerType", "GITEA")
                        .param("url", "https://gitea.example.com").param("transport", "HTTP"))
                .andExpect(flash().attributeExists("error")).andReturn();
        Assertions.assertEquals(
                messageSource.getMessage("flash.staleIntegration", null,
                        LocaleContextHolder.getLocale()),
                result.getFlashMap().get("error"));
    }

    @Test
    void save_managedKeyRotationPreservesHostTrustAfterOrderedCleanup() throws Exception {
        GitIntegration existing = managedIntegration();
        when(gitIntegrationService.findById(7L)).thenReturn(Optional.of(existing));
        when(gitIntegrationService.prepareManagedSshKeyRemoval(7L, 3L)).thenReturn(existing);
        when(giteaSshSetupService.removeManagedKey(existing, null)).thenReturn(existing);
        mockMvc.perform(post("/git-integrations/save").with(user("admin").roles("ADMIN")).with(csrf())
                        .param("lockVersion", "3").param("id", "7").param("name", "production").param("providerType", "GITEA")
                        .param("url", existing.getUrl()).param("transport", "SSH").param("sshPrivateKey", "new-private"))
                .andExpect(flash().attributeExists("success"));
        var order = Mockito.inOrder(gitIntegrationService, giteaSshSetupService);
        order.verify(gitIntegrationService).validateSave(any(), eq(false), eq(true));
        order.verify(gitIntegrationService).prepareManagedSshKeyRemoval(7L, 3L);
        order.verify(giteaSshSetupService).removeManagedKey(existing, null);
        order.verify(gitIntegrationService).save(argThat(input -> input.getTransport() == GitTransport.SSH
                && "new-private".equals(input.getSshPrivateKey()) && "trusted-hosts".equals(input.getSshKnownHosts())),
                eq(false), eq(true));
    }

    @Test
    void save_failedManagedCleanupDoesNotSaveNewEndpointOrClearTracking() throws Exception {
        GitIntegration existing = managedIntegration();
        when(gitIntegrationService.findById(7L)).thenReturn(Optional.of(existing));
        when(gitIntegrationService.prepareManagedSshKeyRemoval(7L, 3L)).thenReturn(existing);
        mockMvc.perform(post("/git-integrations/save").with(user("admin").roles("ADMIN")).with(csrf())
                        .param("lockVersion", "3").param("id", "7").param("name", "production").param("providerType", "GITEA")
                        .param("url", "https://new.example.com").param("transport", "SSH").param("token", "new-token")
                        .param("sshPrivateKey", "replacement-key").param("sshKnownHosts", "new-hosts"))
                .andExpect(flash().attributeExists("error"));
        verify(giteaSshSetupService).removeManagedKey(existing, null);
        verify(gitIntegrationService, Mockito.never()).save(any(), anyBoolean(), anyBoolean());
        verify(gitIntegrationService, Mockito.never()).finishManagedSshKeyRemoval(any(), any());
    }

    @Test
    void save_explicitHttpSelectionUsesReplacementTokenForCleanup() throws Exception {
        GitIntegration existing = managedIntegration();
        when(gitIntegrationService.findById(7L)).thenReturn(Optional.of(existing));
        when(gitIntegrationService.prepareManagedSshKeyRemoval(7L, 3L)).thenReturn(existing);
        when(giteaSshSetupService.removeManagedKey(existing, "new-token")).thenReturn(existing);
        mockMvc.perform(post("/git-integrations/save").with(user("admin").roles("ADMIN")).with(csrf())
                        .param("lockVersion", "3").param("id", "7").param("name", "production").param("providerType", "GITEA")
                        .param("url", existing.getUrl()).param("transport", "HTTP").param("token", "new-token"))
                .andExpect(flash().attributeExists("success"));
        verify(gitIntegrationService).save(argThat(input -> input.getTransport() == GitTransport.HTTP
                && "new-token".equals(input.getToken()) && input.getSshPrivateKey() == null), eq(false), eq(true));
    }

    @Test
    void delete_failureRetainsIntegrationAndRetryFinishesCleanupBeforeDeletion() throws Exception {
        GitIntegration existing = managedIntegration();
        when(gitIntegrationService.beginDelete(7L)).thenReturn(Optional.of(existing));
        when(giteaSshSetupService.removeManagedKey(existing, null)).thenReturn(null, existing);
        mockMvc.perform(post("/git-integrations/7/delete").with(user("admin").roles("ADMIN")).with(csrf()))
                .andExpect(flash().attributeExists("error"));
        verify(gitIntegrationService, Mockito.never()).completeDelete(7L, 3L);
        mockMvc.perform(post("/git-integrations/7/delete").with(user("admin").roles("ADMIN")).with(csrf()))
                .andExpect(flash().attributeExists("success"));
        var order = Mockito.inOrder(gitIntegrationService, giteaSshSetupService);
        order.verify(giteaSshSetupService, Mockito.times(2)).removeManagedKey(existing, null);
        order.verify(gitIntegrationService).completeDelete(7L, 3L);
    }

    @Test
    void delete_assignedIntegrationDoesNotStartRemoteCleanup() throws Exception {
        Mockito.doThrow(new IllegalStateException("used by bot"))
                .when(gitIntegrationService).beginDelete(7L);
        mockMvc.perform(post("/git-integrations/7/delete").with(user("admin").roles("ADMIN")).with(csrf()))
                .andExpect(flash().attributeExists("error"));
        Mockito.verifyNoInteractions(giteaSshSetupService);
        verify(gitIntegrationService, Mockito.never()).prepareManagedSshKeyRemoval(any(), any());
    }

    @ParameterizedTest
    @ValueSource(strings = {"preview", "confirm", "save", "delete"})
    void upstreamFailureDoesNotExposeResponseBodyOrCause(String operation, CapturedOutput output) throws Exception {
        String sentinel = "test-only-response-token-sentinel";
        var upstream = HttpClientErrorException.create(
                HttpStatus.BAD_REQUEST, "Bad request", null,
                sentinel.getBytes(StandardCharsets.UTF_8), StandardCharsets.UTF_8);
        var failure = new IllegalStateException("upstream failed: " + sentinel, upstream);
        var request = post("/git-integrations/save");
        switch (operation) {
            case "preview" -> {
                when(giteaSshSetupService.preview(7L)).thenThrow(failure);
                request = get("/git-integrations/7/ssh/setup");
            }
            case "confirm" -> {
                when(giteaSshSetupService.setup(7L, 3L, "scan", true)).thenThrow(failure);
                request = post("/git-integrations/7/ssh/setup").param("lockVersion", "3").param("confirmation", "scan").param("confirmed", "true");
            }
            case "save" -> when(gitIntegrationService.save(any(), anyBoolean(), anyBoolean())).thenThrow(failure);
            case "delete" -> {
                Mockito.doThrow(failure).when(gitIntegrationService).beginDelete(7L);
                request = post("/git-integrations/7/delete");
            }
        }
        var result = mockMvc.perform(request.with(user("admin").roles("ADMIN")).with(csrf()))
                .andExpect(status().is3xxRedirection()).andExpect(flash().attributeExists("error")).andReturn();
        Assertions.assertFalse(result.getFlashMap().toString().contains(sentinel));
        Assertions.assertFalse(output.getAll().contains(sentinel));
    }

    @Test
    void newForm_offersAConnectionTest() throws Exception {
        mockMvc.perform(get("/git-integrations/new").with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("id=\"testConnectionBtn\"")))
                .andExpect(content().string(containsString("id=\"testConnectionResult\"")))
                .andExpect(content().string(containsString("id=\"testOrganizationModal\"")))
                .andExpect(content().string(containsString("\\/git-integrations\\/test")));
    }

    @Test
    void testConnection_returnsTheAccountAsJson() throws Exception {
        when(gitConnectionTestService.test(any(), eq("secret"), eq(false), eq("contoso")))
                .thenReturn(GitConnectionTestResult.success(
                        new RepositoryUser("42", "ai_bot", "AI Bot", null, null), "https://dev.azure.com"));

        mockMvc.perform(post("/git-integrations/test").with(user("admin").roles("ADMIN")).with(csrf())
                        .param("providerType", "AZURE_DEVOPS")
                        .param("url", "https://dev.azure.com")
                        .param("token", "secret")
                        .param("testOrganization", "contoso"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.username").value("ai_bot"))
                .andExpect(jsonPath("$.displayName").value("AI Bot"))
                .andExpect(jsonPath("$.email").doesNotExist())
                .andExpect(jsonPath("$.webBaseUrl").value("https://dev.azure.com"))
                .andExpect(jsonPath("$.message").value(messageSource.getMessage(
                        "test.git.success", null, Locale.ENGLISH)));
        verify(gitConnectionTestService).test(argThat(integration ->
                        integration.getProviderType() == RepositoryType.AZURE_DEVOPS
                                && "https://dev.azure.com".equals(integration.getUrl())),
                eq("secret"), eq(false), eq("contoso"));
    }

    @Test
    void testConnection_localizesTheFailureAndKeepsTheDetail() throws Exception {
        when(gitConnectionTestService.test(any(), any(), anyBoolean(), any()))
                .thenReturn(GitConnectionTestResult.failure("test.git.unauthorized", "HTTP 401 Unauthorized", 401));

        mockMvc.perform(post("/git-integrations/test").with(user("admin").roles("ADMIN")).with(csrf())
                        .param("providerType", "GITEA").param("url", "https://gitea.example.com"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.organizationRequired").value(false))
                .andExpect(jsonPath("$.message").value(containsString("HTTP 401")))
                .andExpect(jsonPath("$.detail").value("HTTP 401 Unauthorized"));
    }

    @Test
    void testConnection_asksForAnAzureDevopsOrganizationTheUrlDoesNotName() throws Exception {
        when(gitConnectionTestService.test(any(), any(), anyBoolean(), any()))
                .thenReturn(GitConnectionTestResult.failure(GitConnectionTestResult.ORGANIZATION_REQUIRED, null));

        mockMvc.perform(post("/git-integrations/test").with(user("admin").roles("ADMIN")).with(csrf())
                        .param("providerType", "AZURE_DEVOPS").param("url", "https://dev.azure.com"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.organizationRequired").value(true));
    }

    @Test
    void testConnection_requiresAnAdmin() throws Exception {
        mockMvc.perform(post("/git-integrations/test").with(csrf()).param("providerType", "GITEA"))
                .andExpect(status().is3xxRedirection());
        verify(gitConnectionTestService, Mockito.never()).test(any(), any(), anyBoolean(), any());
    }

    private GitIntegration managedIntegration() {
        GitIntegration integration = new GitIntegration();
        integration.setId(7L);
        integration.setLockVersion(3L);
        integration.setName("production");
        integration.setUrl("https://gitea.example.com");
        integration.setToken("stored-token");
        integration.setTransport(GitTransport.SSH);
        integration.setSshPrivateKey("encrypted-key");
        integration.setSshKnownHosts("trusted-hosts");
        integration.setSshRemoteKeyId(42L);
        integration.setSshRemoteKeyOwnerId(17L);
        integration.setSshRemoteKeyTitle("unique-title");
        return integration;
    }

    @Test
    void clone_opensTheCopyInEditMode() throws Exception {
        GitIntegration clone = new GitIntegration();
        clone.setId(99L);
        when(gitIntegrationService.cloneIntegration(7L))
                .thenReturn(new GitIntegrationService.ClonedGitIntegration(clone, false));

        mockMvc.perform(post("/git-integrations/7/clone").with(user("admin").roles("ADMIN")).with(csrf()))
                .andExpect(redirectedUrl("/git-integrations/99/edit"))
                .andExpect(flash().attributeExists("success"))
                .andExpect(flash().attributeCount(1));
    }

    @Test
    void clone_ofAManagedSshKey_warnsThatTheCopyNeedsItsOwnSetup() throws Exception {
        GitIntegration clone = new GitIntegration();
        clone.setId(99L);
        when(gitIntegrationService.cloneIntegration(7L))
                .thenReturn(new GitIntegrationService.ClonedGitIntegration(clone, true));

        mockMvc.perform(post("/git-integrations/7/clone").with(user("admin").roles("ADMIN")).with(csrf()))
                .andExpect(redirectedUrl("/git-integrations/99/edit"))
                .andExpect(flash().attributeExists("success"))
                .andExpect(flash().attribute("warning", "The copy uses HTTP: the automatically set-up SSH key "
                        + "belongs to the original. Run the SSH setup on the copy to use SSH."));
    }

    @Test
    void clone_ofAnIntegrationBeingDeleted_saysSo() throws Exception {
        when(gitIntegrationService.cloneIntegration(7L))
                .thenThrow(new IllegalStateException("Git Integration deletion is pending"));

        mockMvc.perform(post("/git-integrations/7/clone").with(user("admin").roles("ADMIN")).with(csrf()))
                .andExpect(redirectedUrl("/git-integrations"))
                .andExpect(flash().attribute("error",
                        "This Git Integration is being deleted and cannot be copied."));
    }

    @Test
    void clone_saveFailure_keepsTheExceptionMessageOffThePage() throws Exception {
        when(gitIntegrationService.cloneIntegration(7L))
                .thenThrow(new DataIntegrityViolationException("duplicate key value violates unique constraint"));

        mockMvc.perform(post("/git-integrations/7/clone").with(user("admin").roles("ADMIN")).with(csrf()))
                .andExpect(redirectedUrl("/git-integrations"))
                .andExpect(flash().attribute("error",
                        "Could not create a copy. The application log has the details."));
    }
}
