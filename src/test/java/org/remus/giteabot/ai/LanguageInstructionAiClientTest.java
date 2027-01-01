package org.remus.giteabot.ai;

import org.junit.jupiter.api.Test;
import org.remus.giteabot.ai.model.ChatTurn;
import org.springframework.http.HttpStatus;
import org.springframework.web.client.HttpClientErrorException;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class LanguageInstructionAiClientTest {

    private final AiClient delegate = mock(AiClient.class);
    private final LanguageInstructionAiClient client = new LanguageInstructionAiClient(delegate, "Write in Polish.");

    @Test
    void appendsTheInstructionToTheSystemPrompt() {
        ChatTurn turn = mock(ChatTurn.class);
        when(delegate.chat(any(), anyString(), any(), anyString(), any())).thenReturn(turn);

        ChatTurn result = client.chat(List.of(), "Review this.", List.of(), "You review code.\n", 500);

        assertThat(result).isSameAs(turn);
        verify(delegate).chat(eq(List.of()), eq("Review this."), eq(List.of()),
                eq("You review code.\n\nWrite in Polish."), eq(500));
    }

    @Test
    void aMissingSystemPromptBecomesTheInstruction() {
        assertThat(client.withInstruction(null)).isEqualTo("Write in Polish.");
        assertThat(client.withInstruction("  ")).isEqualTo("Write in Polish.");
    }

    @Test
    void delegatesTheCapabilityAndErrorQuestions() {
        when(delegate.supportsNativeTools()).thenReturn(true);
        RuntimeException overload = new RuntimeException("503 overloaded");
        when(delegate.isProviderUnavailableError(overload)).thenReturn(true);
        HttpClientErrorException tooLong = new HttpClientErrorException(HttpStatus.BAD_REQUEST);
        when(delegate.isPromptTooLongError(tooLong)).thenReturn(true);

        assertThat(client.supportsNativeTools()).isTrue();
        assertThat(client.isProviderUnavailableError(overload)).isTrue();
        assertThat(client.isPromptTooLongError(tooLong)).isTrue();
    }

    @Test
    void passesTheContextWindowOn() {
        AiClient delegate = mock(AiClient.class);
        when(delegate.contextWindowTokens()).thenReturn(30_000);

        assertThat(new LanguageInstructionAiClient(delegate, "x").contextWindowTokens()).isEqualTo(30_000);
    }
}
