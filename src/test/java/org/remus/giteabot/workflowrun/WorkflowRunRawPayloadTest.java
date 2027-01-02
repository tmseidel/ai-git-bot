package org.remus.giteabot.workflowrun;

import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.remus.giteabot.aiusage.AiInteractionRepository;
import org.remus.giteabot.aiusage.AiToolCallRepository;
import org.remus.giteabot.aiusage.model.AiUsageRawPayload;
import org.remus.giteabot.config.AiUsageProperties;
import org.remus.giteabot.workflowrun.model.PrettyPayload;
import org.remus.giteabot.workflowrun.model.PrettyPayloads;
import tools.jackson.databind.ObjectMapper;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** Raw payloads are only shown while raw payload capture is enabled. */
class WorkflowRunRawPayloadTest {

    private final AiInteractionRepository interactionRepository = mock(AiInteractionRepository.class);
    private final AiUsageProperties properties = new AiUsageProperties();
    private final WorkflowRunQueryService service = new WorkflowRunQueryService(mock(WorkflowRunRepository.class),
            interactionRepository, mock(AiToolCallRepository.class), properties, mock(TriggerLinks.class),
            mock(ObjectMapper.class),
            mock(EntityManager.class));

    @Test
    void storedPayloadsAreReadWhenCaptureIsEnabled() {
        properties.setRawPayloadsEnabled(true);
        AiUsageRawPayload payload = new AiUsageRawPayload("req", "res");
        when(interactionRepository.findRawPayloadById(5L)).thenReturn(Optional.of(payload));

        assertThat(service.rawPayload(5L)).contains(payload);
    }

    @Test
    void storedPayloadsAreNotShownWhenCaptureIsDisabled() {
        properties.setRawPayloadsEnabled(false);

        assertThat(service.rawPayload(5L)).isEmpty();
        assertThat(service.prettyPayload(5L)).isEmpty();
        verifyNoInteractions(interactionRepository);
    }

    @Test
    void prettyViewKnowsTheConfiguredLengthLimit() {
        properties.setRawPayloadsEnabled(true);
        properties.setMaxRawPayloadLength(10);
        when(interactionRepository.findRawPayloadById(5L))
                .thenReturn(Optional.of(new AiUsageRawPayload("{\"messages\":", null)));

        PrettyPayloads pretty = service.prettyPayload(5L).orElseThrow();

        assertThat(pretty.maxRawPayloadLength()).isEqualTo(10);
        assertThat(pretty.request().state()).isEqualTo(PrettyPayload.State.TRUNCATED);
        assertThat(pretty.response().state()).isEqualTo(PrettyPayload.State.ABSENT);
    }
}
