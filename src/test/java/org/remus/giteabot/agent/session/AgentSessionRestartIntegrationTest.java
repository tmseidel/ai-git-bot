package org.remus.giteabot.agent.session;

import org.junit.jupiter.api.Test;
import org.remus.giteabot.agent.session.entity.AgentSession;
import org.remus.giteabot.agent.session.model.PendingMessage;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * End-to-end proof that restarting a {@code FAILED} session (#764) works on the real schema: the
 * session row is reused — {@code agent_sessions} allows only one per issue — while the failed
 * run's conversation history, branch and pull request are gone, so the new run does not replay
 * them.
 */
@SpringBootTest
@ActiveProfiles("test")
class AgentSessionRestartIntegrationTest {

    @Autowired private AgentSessionRepository repository;
    @Autowired private AgentSessionService service;
    @Autowired private TransactionTemplate tx;

    @Test
    void restartFailedSession_dropsTheFailedHistoryAndKeepsTheRow() {
        Long id = tx.execute(s -> service.createSession("owner", "repo", 9_000_005L, "Failed run").getId());
        tx.executeWithoutResult(s -> {
            service.flushMessages(id, List.of(new PendingMessage("user", "kickoff"),
                    new PendingMessage("assistant", "I cannot do that")), 100L, 20L);
            AgentSession session = repository.findById(id).orElseThrow();
            service.setBranchName(session, "ai-agent/issue-9000005");
            service.setPrNumber(session, 4711L);
            service.setStatus(session, AgentSession.AgentSessionStatus.FAILED);
        });

        AgentSession restarted = tx.execute(s -> service.restartFailedSession(
                "owner", "repo", 9_000_005L, AgentSession.AgentSessionType.CODING).orElseThrow());
        assertThat(restarted.getId()).isEqualTo(id);
        assertThat(restarted.getStatus()).isEqualTo(AgentSession.AgentSessionStatus.IN_PROGRESS);
        assertThat(restarted.getBranchName()).isNull();
        assertThat(restarted.getPrNumber()).isNull();
        assertThat(restarted.getMessages()).isEmpty();

        AgentSession reloaded = tx.execute(s -> {
            AgentSession session = repository.findById(id).orElseThrow();
            session.getMessages().size(); // force-initialise within the transaction
            return session;
        });
        assertThat(reloaded.getId()).isEqualTo(id);
        assertThat(reloaded.getMessages()).isEmpty();
        assertThat(reloaded.getTotalInputTokens()).isEqualTo(100L);
        assertThat(reloaded.getTotalOutputTokens()).isEqualTo(20L);
    }
}
