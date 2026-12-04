package org.remus.giteabot.security.ui;

import lombok.RequiredArgsConstructor;
import org.remus.giteabot.security.ui.model.SecurityFilterForm;
import org.remus.giteabot.security.ui.model.SecurityViews;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import tools.jackson.databind.ObjectMapper;

import java.util.Locale;
import java.util.Map;

/**
 * The Security page: known vulnerabilities in the scanned pull-request head commits, as absolute
 * figures per commit grouped by branch, and the AI verdicts of the cve-impact workflow. Read-only;
 * one tab per section, filters and paging as on the Review quality page.
 */
@Controller
@RequiredArgsConstructor
public class SecurityPageController {

    static final String BASE = "/security";

    private final SecurityPageService service;
    private final ObjectMapper objectMapper;

    @GetMapping(BASE)
    public String overview(@ModelAttribute("filter") SecurityFilterForm filter, Model model) {
        SecurityViews.OverviewView view = service.overview(filter, locale());
        common(model, "overview", view.charts());
        model.addAttribute("view", view);
        return "security/overview";
    }

    @GetMapping(BASE + "/branches")
    public String branches(@ModelAttribute("filter") SecurityFilterForm filter, Model model) {
        common(model, "branches", Map.of());
        model.addAttribute("view", service.branches(filter, locale()));
        return "security/branches";
    }

    @GetMapping(BASE + "/commits")
    public String commits(@ModelAttribute("filter") SecurityFilterForm filter, Model model) {
        common(model, "commits", Map.of());
        model.addAttribute("view", service.commits(filter, locale()));
        return "security/commits";
    }

    @GetMapping(BASE + "/vulnerabilities")
    public String vulnerabilities(@ModelAttribute("filter") SecurityFilterForm filter, Model model) {
        common(model, "vulnerabilities", Map.of());
        model.addAttribute("view", service.vulnerabilities(filter, locale()));
        return "security/vulnerabilities";
    }

    @GetMapping(BASE + "/vulnerabilities/{primaryId}")
    public String vulnerability(@PathVariable String primaryId, @ModelAttribute("filter") SecurityFilterForm filter,
                                Model model) {
        common(model, "vulnerabilities", Map.of());
        model.addAttribute("view", service.detail(primaryId, filter, locale()));
        return "security/vulnerability";
    }

    private void common(Model model, String tab, Map<String, Object> charts) {
        model.addAttribute("activeNav", "security");
        model.addAttribute("tab", tab);
        model.addAttribute("bots", service.botOptions());
        model.addAttribute("projects", service.projectOptions());
        model.addAttribute("ecosystems", service.ecosystemOptions());
        model.addAttribute("chartsJson", scriptSafe(objectMapper.writeValueAsString(charts)));
        model.addAttribute("maxChartBranches", SecurityFigures.MAX_CHART_BRANCHES);
    }

    /** JSON placed inside a {@code <script>} element: labels carry branch names, so nothing may close it. */
    static String scriptSafe(String json) {
        return json.replace("<", "\\u003c").replace(">", "\\u003e").replace("&", "\\u0026");
    }

    private static Locale locale() {
        return LocaleContextHolder.getLocale();
    }
}
