package org.remus.giteabot.agent.validation;

import org.remus.giteabot.agent.filetransfer.FileTransferService;
import org.remus.giteabot.agent.packagemanager.PackageManagerDetector;
import org.remus.giteabot.agent.packagemanager.YarnCommandBuilder;
import org.remus.giteabot.agent.tools.ToolCatalog;
import org.remus.giteabot.config.AgentConfigProperties;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

/**
 * Builds a {@link ToolExecutionService} for tests, wired like production: the built-in tools are
 * found by component scan, so a new tool is picked up without touching this class.
 */
public final class ToolExecutionServices {

    private static final String BUILTIN_TOOLS_PACKAGE = "org.remus.giteabot.agent.tools.builtin";

    private ToolExecutionServices() {
    }

    public static ToolExecutionService create(AgentConfigProperties config) {
        return create(config, new ToolCatalog(config));
    }

    public static ToolExecutionService create(AgentConfigProperties config, ToolCatalog catalog) {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            context.registerBean(AgentConfigProperties.class, () -> config);
            context.registerBean(ToolCatalog.class, () -> catalog);
            context.registerBean(PackageManagerDetector.class, PackageManagerDetector::new);
            context.registerBean(YarnCommandBuilder.class, () -> new YarnCommandBuilder(config));
            context.registerBean(FileTransferService.class, () -> new FileTransferService(config));
            context.scan(BUILTIN_TOOLS_PACKAGE);
            context.registerBean(ToolExecutionService.class);
            context.refresh();
            // The tools hold no resources, so they stay usable after the context is closed.
            return context.getBean(ToolExecutionService.class);
        }
    }
}
