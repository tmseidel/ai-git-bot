package org.remus.giteabot.admin;

import org.remus.giteabot.admin.entity.AiIntegration;
import org.remus.giteabot.admin.entity.Bot;
import org.remus.giteabot.admin.entity.GitIntegration;
import org.remus.giteabot.repository.model.RepositoryType;

/** Bot fixtures for tests that build {@link Bot}s without the database. */
public final class TestBots {

    private TestBots() {
    }

    /**
     * Gives {@code bot} the AI and Git integrations every stored bot has (both are not nullable);
     * the audit trigger reads their names, {@code test-ai} and {@code test-git}.
     */
    public static Bot withIntegrations(Bot bot) {
        AiIntegration ai = new AiIntegration();
        ai.setName("test-ai");
        bot.setAiIntegration(ai);
        GitIntegration git = new GitIntegration();
        git.setName("test-git");
        git.setProviderType(RepositoryType.GITEA);
        bot.setGitIntegration(git);
        return bot;
    }
}
