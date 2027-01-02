package org.remus.giteabot.ai;

import org.junit.jupiter.api.Test;
import org.remus.giteabot.agent.tools.ToolCatalog;
import org.remus.giteabot.agent.tools.model.ToolRole;
import org.remus.giteabot.config.AgentConfigProperties;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ToolNameSanitizerTest {

    @Test
    void everyDefaultToolNameIsAcceptedByProvidersAndMapsBack() {
        ToolCatalog catalog = new ToolCatalog(new AgentConfigProperties());
        List<String> names = new ArrayList<>(catalog.validationToolNames());
        for (ToolRole role : ToolRole.values()) {
            names.addAll(catalog.builtinToolNames(role));
        }

        assertThat(names).contains("g++").allSatisfy(name -> {
            assertThat(ToolNameSanitizer.sanitize(name)).matches("[a-zA-Z0-9_-]+");
            assertThat(ToolNameSanitizer.desanitize(ToolNameSanitizer.sanitize(name))).isEqualTo(name);
        });
    }

    @Test
    void plusNextToColonOrUnderscoreMapsBack() {
        for (String name : List.of("mcp:server:g++", "mcp:c+:+read", "a_+_b")) {
            assertThat(ToolNameSanitizer.desanitize(ToolNameSanitizer.sanitize(name))).isEqualTo(name);
        }
        assertThat(ToolNameSanitizer.sanitize("mcp:github:issue_read")).isEqualTo("mcp__github__issue_read");
    }

    @Test
    void everyCharacterOutsideTheProviderAlphabetIsEncodedAndMapsBack() {
        for (String name : List.of("mcp:docs:search.pages", "mcp:my server:a/b(c)", "mcp:x:caf\u00e9", "a.\ud83d\ude00", "g++")) {
            String sent = ToolNameSanitizer.sanitize(name);
            assertThat(sent).matches("[a-zA-Z0-9_-]+");
            assertThat(ToolNameSanitizer.desanitize(sent)).isEqualTo(name);
        }
    }
}
