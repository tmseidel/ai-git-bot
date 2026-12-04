package org.remus.giteabot.metrics;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.remus.giteabot.agent.session.AgentSessionRepository;
import org.remus.giteabot.agent.session.entity.AgentSession;
import org.remus.giteabot.aiusage.AiInteractionRepository;
import org.remus.giteabot.audit.PrAuditEventRepository;
import org.remus.giteabot.audit.model.AuditEventType;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class PrometheusMetricsRegistrarTest {

    private MeterRegistry registry;
    private PrAuditEventRepository auditRepository;
    private AiInteractionRepository usageRepository;
    private AgentSessionRepository sessionRepository;
    private PrometheusMetricsRegistrar registrar;

    @BeforeEach
    void setUp() {
        registry = new SimpleMeterRegistry();
        auditRepository = mock(PrAuditEventRepository.class);
        usageRepository = mock(AiInteractionRepository.class);
        sessionRepository = mock(AgentSessionRepository.class);
        registrar = new PrometheusMetricsRegistrar(registry, auditRepository, usageRepository,
                sessionRepository);
    }

    @Test
    void registersReviewAndFindingGaugesFromAuditCounts() {
        when(auditRepository.countByEventType(AuditEventType.REVIEW_COMPLETED)).thenReturn(7L);
        when(auditRepository.countByEventType(AuditEventType.FINDING_POSTED)).thenReturn(5L);
        when(usageRepository.findDistinctAiIntegrationNames()).thenReturn(List.of());
        when(usageRepository.countFailedCallsStartedAfter(Instant.EPOCH)).thenReturn(0L);

        registrar.registerGauges();

        assertThat(gaugeValue("giteabot.reviews")).isEqualTo(7.0);
        assertThat(gaugeValue("giteabot.findings")).isEqualTo(5.0);
    }

    @Test
    void registersAiUsageGaugesPerIntegration() {
        when(auditRepository.countByEventType(AuditEventType.REVIEW_COMPLETED)).thenReturn(0L);
        when(auditRepository.countByEventType(AuditEventType.FINDING_POSTED)).thenReturn(0L);
        when(usageRepository.findDistinctAiIntegrationNames()).thenReturn(List.of("OpenAI", "anthropic"));
        when(usageRepository.sumInputTokensByAiIntegrationName("OpenAI")).thenReturn(1200L);
        when(usageRepository.sumOutputTokensByAiIntegrationName("OpenAI")).thenReturn(400L);
        when(usageRepository.sumInputTokensByAiIntegrationName("anthropic")).thenReturn(800L);
        when(usageRepository.sumOutputTokensByAiIntegrationName("anthropic")).thenReturn(200L);
        when(usageRepository.countFailedCallsStartedAfter(Instant.EPOCH)).thenReturn(0L);

        registrar.registerGauges();

        assertThat(gaugeValue("giteabot.ai_usage.input_tokens", "integration", "openai")).isEqualTo(1200.0);
        assertThat(gaugeValue("giteabot.ai_usage.output_tokens", "integration", "openai")).isEqualTo(400.0);
        assertThat(gaugeValue("giteabot.ai_usage.input_tokens", "integration", "anthropic")).isEqualTo(800.0);
        assertThat(gaugeValue("giteabot.ai_usage.output_tokens", "integration", "anthropic")).isEqualTo(200.0);
    }

    @Test
    void registersFallbackGaugeWhenNoUsageRecordsExist() {
        when(auditRepository.countByEventType(AuditEventType.REVIEW_COMPLETED)).thenReturn(0L);
        when(auditRepository.countByEventType(AuditEventType.FINDING_POSTED)).thenReturn(0L);
        when(usageRepository.findDistinctAiIntegrationNames()).thenReturn(List.of());
        when(usageRepository.countFailedCallsStartedAfter(Instant.EPOCH)).thenReturn(0L);

        registrar.registerGauges();

        assertThat(gaugeValue("giteabot.ai_usage.input_tokens", "integration", "unknown")).isEqualTo(0.0);
        assertThat(gaugeValue("giteabot.ai_usage.output_tokens", "integration", "unknown")).isEqualTo(0.0);
    }

    @Test
    void registersAiErrorGauge() {
        when(auditRepository.countByEventType(AuditEventType.REVIEW_COMPLETED)).thenReturn(0L);
        when(auditRepository.countByEventType(AuditEventType.FINDING_POSTED)).thenReturn(0L);
        when(usageRepository.findDistinctAiIntegrationNames()).thenReturn(List.of());
        when(usageRepository.countFailedCallsStartedAfter(Instant.EPOCH)).thenReturn(11L);

        registrar.registerGauges();

        assertThat(gaugeValue("giteabot.ai_errors")).isEqualTo(11.0);
    }

    @Test
    void registersAuditToolCallGauge() {
        when(auditRepository.countByEventType(AuditEventType.REVIEW_COMPLETED)).thenReturn(0L);
        when(auditRepository.countByEventType(AuditEventType.FINDING_POSTED)).thenReturn(0L);
        when(auditRepository.countByEventType(AuditEventType.TOOL_CALL_EXECUTED)).thenReturn(42L);
        when(usageRepository.findDistinctAiIntegrationNames()).thenReturn(List.of());
        when(usageRepository.countFailedCallsStartedAfter(Instant.EPOCH)).thenReturn(0L);

        registrar.registerGauges();

        assertThat(gaugeValue("giteabot.audit.tool_calls")).isEqualTo(42.0);
    }

    @Test
    void registersAgentSessionGaugesPerStatus() {
        when(auditRepository.countByEventType(AuditEventType.REVIEW_COMPLETED)).thenReturn(0L);
        when(auditRepository.countByEventType(AuditEventType.FINDING_POSTED)).thenReturn(0L);
        when(usageRepository.findDistinctAiIntegrationNames()).thenReturn(List.of());
        when(usageRepository.countFailedCallsStartedAfter(Instant.EPOCH)).thenReturn(0L);
        // An answer-only run ends as ANSWERED, not FAILED — the gauge is the signal
        // operators alert on instead of the (deliberately neutral) issue comment.
        when(sessionRepository.countByStatus(AgentSession.AgentSessionStatus.ANSWERED)).thenReturn(3L);
        when(sessionRepository.countByStatus(AgentSession.AgentSessionStatus.FAILED)).thenReturn(1L);

        registrar.registerGauges();

        assertThat(gaugeValue("giteabot.agent_sessions", "status", "answered")).isEqualTo(3.0);
        assertThat(gaugeValue("giteabot.agent_sessions", "status", "failed")).isEqualTo(1.0);
        assertThat(gaugeValue("giteabot.agent_sessions", "status", "in_progress")).isEqualTo(0.0);
    }

    private double gaugeValue(String name, String... tags) {
        Gauge gauge = registry.find(name).tags(tags).gauge();
        assertThat(gauge).as("gauge %s with tags %s", name, List.of(tags)).isNotNull();
        return gauge.value();
    }
}
