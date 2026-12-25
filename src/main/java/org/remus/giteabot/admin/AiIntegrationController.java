package org.remus.giteabot.admin;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.remus.giteabot.admin.entity.AiIntegration;
import org.remus.giteabot.ai.AiProviderRegistry;
import org.remus.giteabot.ai.model.AiProviderType;
import org.remus.giteabot.ai.openrouter.OpenRouterDataCollection;
import org.remus.giteabot.ai.openrouter.OpenRouterPresets;
import org.remus.giteabot.ai.openrouter.OpenRouterRegion;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;

@Slf4j
@Controller
@RequestMapping("/ai-integrations")
@RequiredArgsConstructor
public class AiIntegrationController {

    private final AiIntegrationService aiIntegrationService;
    private final AiProviderRegistry providerRegistry;
    private final MessageSource messageSource;
    private final AiConnectionTestService connectionTestService;

    @GetMapping
    public String list(Model model) {
        List<AiIntegration> integrations = aiIntegrationService.findAll();
        model.addAttribute("integrations", integrations);
        model.addAttribute("activeNav", "ai-integrations");
        return "ai-integrations/list";
    }

    @GetMapping("/new")
    public String newForm(Model model) {
        model.addAttribute("integration", new AiIntegration());
        addProviderMetadataToModel(model, null);
        model.addAttribute("fallbackCandidates", fallbackCandidates(null));
        model.addAttribute("activeNav", "ai-integrations");
        return "ai-integrations/form";
    }

    @GetMapping("/{id}/edit")
    public String editForm(@PathVariable Long id, Model model, RedirectAttributes redirectAttributes) {
        return aiIntegrationService.findById(id)
                .map(integration -> {
                    model.addAttribute("integration", integration);
                    addProviderMetadataToModel(model, integration.getProviderType());
                    model.addAttribute("fallbackCandidates", fallbackCandidates(id));
                    model.addAttribute("activeNav", "ai-integrations");
                    return "ai-integrations/form";
                })
                .orElseGet(() -> {
                    redirectAttributes.addFlashAttribute("error", messageSource.getMessage("flash.aiNotFound", null, LocaleContextHolder.getLocale()));
                    return "redirect:/ai-integrations";
                });
    }

    /** Every other integration: the choices for the fallback of the integration {@code id}. */
    private List<AiIntegration> fallbackCandidates(Long id) {
        return aiIntegrationService.findAll().stream()
                .filter(candidate -> !candidate.getId().equals(id))
                .toList();
    }

    /**
     * @param currentProvider the provider of the edited integration, {@code null} for a new one; a
     *                        deprecated provider is offered only to integrations that already use it
     */
    private void addProviderMetadataToModel(Model model, AiProviderType currentProvider) {
        model.addAttribute("providerTypes", providerRegistry.getProviderTypes().stream()
                .filter(type -> type == currentProvider || !providerRegistry.isDeprecated(type))
                .toList());
        model.addAttribute("defaultApiUrls", providerRegistry.getDefaultApiUrls());
        model.addAttribute("suggestedModels", providerRegistry.getSuggestedModels());
        model.addAttribute("apiKeyRequirements", providerRegistry.getApiKeyRequirements());
        model.addAttribute("providerFlavors", providerRegistry.getFlavors());
        model.addAttribute("openRouterRegions", OpenRouterRegion.values());
        model.addAttribute("openRouterDataCollections", OpenRouterDataCollection.values());
        model.addAttribute("openRouterPresetMarker", OpenRouterPresets.MODEL_MARKER);
    }

    @PostMapping("/save")
    public String save(@Valid @ModelAttribute AiIntegration integration,
                       BindingResult bindingResult,
                       @RequestParam(required = false) String apiKey,
                       @RequestParam(required = false, defaultValue = "false") boolean clearApiKey,
                       @RequestParam(required = false) Long fallbackIntegrationId,
                       RedirectAttributes redirectAttributes) {
        // Numeric form mistakes get a safe flash message; malformed non-numeric settings stay HTTP 400.
        int numericErrors = bindingResult.getFieldErrorCount("maxTokens")
                + bindingResult.getFieldErrorCount("contextWindowTokens")
                + bindingResult.getFieldErrorCount("parallelWorkerLimit")
                + bindingResult.getFieldErrorCount("priceInputPerMtok")
                + bindingResult.getFieldErrorCount("priceOutputPerMtok")
                + bindingResult.getFieldErrorCount("priceCacheWritePerMtok")
                + bindingResult.getFieldErrorCount("priceCacheReadPerMtok");
        if (bindingResult.getErrorCount() > numericErrors) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid AI integration settings");
        }
        // The form limits the value in the browser; this stops a hand-made POST
        // from storing a value the limiter would read as "unlimited".
        if (bindingResult.hasErrors()) {
            redirectAttributes.addFlashAttribute("error", messageSource.getMessage(
                    bindingErrorMessageKey(bindingResult), null, LocaleContextHolder.getLocale()));
            return "redirect:/ai-integrations";
        }
        try {
            // The key form field is a one-way write: only override when a new
            // key is provided. Blank means "keep the stored key" and the
            // explicit Clear button requests removal - both resolved in the
            // service so the kept ciphertext is never re-encrypted.
            if (apiKey != null && !apiKey.isBlank()) {
                integration.setApiKey(apiKey);
            }
            // Only the id comes from the form; the service checks it and loads the stored row.
            AiIntegration fallback = null;
            if (fallbackIntegrationId != null) {
                fallback = new AiIntegration();
                fallback.setId(fallbackIntegrationId);
            }
            integration.setFallbackIntegration(fallback);
            aiIntegrationService.save(integration, clearApiKey);
            redirectAttributes.addFlashAttribute("success", messageSource.getMessage("flash.aiSaved", null, LocaleContextHolder.getLocale()));
        } catch (Exception e) {
            log.error("Failed to save AI Integration", e);
            redirectAttributes.addFlashAttribute("error", messageSource.getMessage("flash.saveFailed", new Object[]{e.getMessage()}, LocaleContextHolder.getLocale()));
        }
        return "redirect:/ai-integrations";
    }

    /**
     * Tests the integration as currently entered in the form, without saving
     * it. Returns the localized outcome of each probe as JSON.
     */
    @PostMapping("/test-connection")
    @ResponseBody
    public Map<String, Object> testConnection(@ModelAttribute AiIntegration integration,
                                              BindingResult bindingResult,
                                              @RequestParam(required = false) String apiKey,
                                              @RequestParam(required = false, defaultValue = "false") boolean clearApiKey) {
        Locale locale = LocaleContextHolder.getLocale();
        AiConnectionTestService.Result result = bindingResult.hasErrors()
                ? AiConnectionTestService.Result.configurationFailure(bindingErrorMessageKey(bindingResult))
                : connectionTestService.test(integration, apiKey, clearApiKey);
        List<Map<String, String>> steps = result.steps().stream()
                .map(step -> {
                    Map<String, String> json = new LinkedHashMap<>();
                    json.put("title", messageSource.getMessage("aiTest.step." + step.name(), null, locale));
                    json.put("status", step.status().name());
                    json.put("message", messageSource.getMessage(step.messageKey(), step.args().toArray(), locale));
                    if (step.detail() != null) {
                        json.put("detail", step.detail());
                    }
                    return json;
                })
                .toList();
        return Map.of("steps", steps);
    }

    private static String bindingErrorMessageKey(BindingResult bindingResult) {
        int priceErrors = bindingResult.getFieldErrorCount("priceInputPerMtok")
                + bindingResult.getFieldErrorCount("priceOutputPerMtok")
                + bindingResult.getFieldErrorCount("priceCacheWritePerMtok")
                + bindingResult.getFieldErrorCount("priceCacheReadPerMtok");
        if (bindingResult.getErrorCount() == priceErrors) {
            return "flash.aiPricesInvalid";
        }
        return bindingResult.getErrorCount() == bindingResult.getFieldErrorCount("parallelWorkerLimit")
                ? "flash.aiWorkerLimitOutOfRange" : "flash.aiNumericFieldsInvalid";
    }

    /**
     * Creates a copy of the integration and opens it in edit mode: the stored API
     * key is carried over, so usually only the name and the model need changing.
     */
    @PostMapping("/{id}/clone")
    public String clone(@PathVariable Long id, RedirectAttributes redirectAttributes) {
        try {
            AiIntegration clone = aiIntegrationService.cloneIntegration(id);
            redirectAttributes.addFlashAttribute("success", messageSource.getMessage(
                    "flash.aiCloned", null, LocaleContextHolder.getLocale()));
            return "redirect:/ai-integrations/" + clone.getId() + "/edit";
        } catch (IllegalArgumentException e) {
            redirectAttributes.addFlashAttribute("error", messageSource.getMessage(
                    "flash.aiNotFound", null, LocaleContextHolder.getLocale()));
        } catch (Exception e) {
            log.error("Failed to clone AI Integration {}", id, e);
            redirectAttributes.addFlashAttribute("error", messageSource.getMessage(
                    "flash.cloneFailed", null, LocaleContextHolder.getLocale()));
        }
        return "redirect:/ai-integrations";
    }

    @PostMapping("/{id}/delete")
    public String delete(@PathVariable Long id, RedirectAttributes redirectAttributes) {
        try {
            aiIntegrationService.deleteById(id);
            redirectAttributes.addFlashAttribute("success", messageSource.getMessage("flash.aiDeleted", null, LocaleContextHolder.getLocale()));
        } catch (Exception e) {
            log.error("Failed to delete AI Integration", e);
            redirectAttributes.addFlashAttribute("error", messageSource.getMessage("flash.deleteFailed", new Object[]{e.getMessage()}, LocaleContextHolder.getLocale()));
        }
        return "redirect:/ai-integrations";
    }
}
