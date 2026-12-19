package org.remus.giteabot.mcpserver;

import lombok.RequiredArgsConstructor;
import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

/**
 * The MCP server block of the General application settings: switching the server on and off, and
 * the signed-in admin's access token. A new token is handed to the page once, as a flash
 * attribute; afterwards only its creation time is known.
 */
@Controller
@RequestMapping("/system-settings/mcp-server")
@RequiredArgsConstructor
public class McpServerSettingsController {

    static final String REDIRECT = "redirect:/system-settings#mcp-server";

    private final McpServerAccessService accessService;
    private final MessageSource messageSource;

    @PostMapping
    public String save(@RequestParam(name = "enabled", defaultValue = "false") boolean enabled,
                       Authentication authentication, RedirectAttributes redirectAttributes) {
        accessService.setEnabled(enabled, authentication.getName());
        redirectAttributes.addFlashAttribute("success",
                message(enabled ? "flash.mcpServerEnabled" : "flash.mcpServerDisabled"));
        return REDIRECT;
    }

    @PostMapping("/token")
    public String generateToken(Authentication authentication, RedirectAttributes redirectAttributes) {
        redirectAttributes.addFlashAttribute("mcpServerNewToken", accessService.generateToken(authentication.getName()));
        redirectAttributes.addFlashAttribute("success", message("flash.mcpServerTokenGenerated"));
        return REDIRECT;
    }

    @PostMapping("/token/revoke")
    public String revokeToken(Authentication authentication, RedirectAttributes redirectAttributes) {
        accessService.revokeToken(authentication.getName());
        redirectAttributes.addFlashAttribute("success", message("flash.mcpServerTokenRevoked"));
        return REDIRECT;
    }

    private String message(String key) {
        return messageSource.getMessage(key, null, LocaleContextHolder.getLocale());
    }
}
