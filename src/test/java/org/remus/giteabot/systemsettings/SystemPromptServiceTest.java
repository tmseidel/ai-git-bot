package org.remus.giteabot.systemsettings;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.remus.giteabot.admin.BotRepository;
import org.remus.giteabot.admin.entity.Bot;
import org.remus.giteabot.systemsettings.entity.SystemPrompt;

import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class SystemPromptServiceTest {

    @Mock
    private SystemPromptRepository systemPromptRepository;

    @Mock
    private BotRepository botRepository;

    @InjectMocks
    private SystemPromptService systemPromptService;

    @Test
    void deleteById_defaultEntry_throws() {
        SystemPrompt systemPrompt = new SystemPrompt();
        systemPrompt.setId(1L);
        systemPrompt.setDefaultEntry(true);
        when(systemPromptRepository.findById(1L)).thenReturn(Optional.of(systemPrompt));

        IllegalStateException exception = assertThrows(IllegalStateException.class,
                () -> systemPromptService.deleteById(1L));

        assertEquals("The default system prompt cannot be deleted", exception.getMessage());
        verify(systemPromptRepository, never()).delete(any());
    }

    @Test
    void deleteById_promptUsedByBots_throwsWithBotNames() {
        SystemPrompt systemPrompt = new SystemPrompt();
        systemPrompt.setId(2L);
        Bot bot = new Bot();
        bot.setName("Review Bot");
        when(systemPromptRepository.findById(2L)).thenReturn(Optional.of(systemPrompt));
        when(botRepository.findBySystemPromptId(2L)).thenReturn(List.of(bot));

        IllegalStateException exception = assertThrows(IllegalStateException.class,
                () -> systemPromptService.deleteById(2L));

        assertTrue(exception.getMessage().contains("Review Bot"));
        verify(systemPromptRepository, never()).delete(any());
    }

    @Test
    void save_requiresBothPromptTexts() {
        SystemPrompt systemPrompt = new SystemPrompt();
        systemPrompt.setName("Custom");
        systemPrompt.setReviewSystemPrompt("review");
        systemPrompt.setReviewAgentSystemPrompt("review-agent");

        IllegalArgumentException exception = assertThrows(IllegalArgumentException.class,
                () -> systemPromptService.save(systemPrompt));

        assertEquals("Issue-Agent System-Prompt is required", exception.getMessage());
        verify(systemPromptRepository, never()).save(any());
    }

    @Test
    void save_requiresName() {
        SystemPrompt systemPrompt = new SystemPrompt();
        systemPrompt.setReviewSystemPrompt("review");
        systemPrompt.setIssueAgentSystemPrompt("agent");
        systemPrompt.setWriterAgentSystemPrompt("writer");
        systemPrompt.setE2ePlannerSystemPrompt("planner");
        systemPrompt.setE2eAuthorSystemPrompt("author");
        systemPrompt.setE2eRunnerSystemPrompt("runner");

        IllegalArgumentException exception = assertThrows(IllegalArgumentException.class,
                () -> systemPromptService.save(systemPrompt));

        assertEquals("Name is required", exception.getMessage());
        verify(systemPromptRepository, never()).save(any());
    }

    @Test
    void save_rejectsDuplicateName() {
        SystemPrompt systemPrompt = baseValidSystemPrompt();
        when(systemPromptRepository.existsByName("Custom")).thenReturn(true);

        IllegalArgumentException exception = assertThrows(IllegalArgumentException.class,
                () -> systemPromptService.save(systemPrompt));

        assertEquals("A system prompt with this name already exists", exception.getMessage());
        verify(systemPromptRepository, never()).save(any());
    }

    @Test
    void save_rejectsSecondDefaultEntry() {
        SystemPrompt existingDefault = new SystemPrompt();
        existingDefault.setId(1L);
        SystemPrompt systemPrompt = baseValidSystemPrompt();
        systemPrompt.setId(2L);
        systemPrompt.setDefaultEntry(true);
        when(systemPromptRepository.existsByNameAndIdNot("Custom", 2L)).thenReturn(false);
        when(systemPromptRepository.findByDefaultEntryTrue()).thenReturn(Optional.of(existingDefault));

        IllegalArgumentException exception = assertThrows(IllegalArgumentException.class,
                () -> systemPromptService.save(systemPrompt));

        assertEquals("Only one default system prompt is allowed", exception.getMessage());
        verify(systemPromptRepository, never()).save(any());
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("missingWorkflowPrompts")
    void save_requiresEveryWorkflowPrompt(String expectedMessage, Consumer<SystemPrompt> blankOutPrompt) {
        SystemPrompt systemPrompt = baseValidSystemPrompt();
        blankOutPrompt.accept(systemPrompt);

        IllegalArgumentException exception = assertThrows(IllegalArgumentException.class,
                () -> systemPromptService.save(systemPrompt));

        assertEquals(expectedMessage, exception.getMessage());
        verify(systemPromptRepository, never()).save(any());
    }

    /** Null, empty and blank prompt texts all count as missing. */
    static Stream<Arguments> missingWorkflowPrompts() {
        return Stream.of(
                missing("E2E Planner System-Prompt is required", prompt -> prompt.setE2ePlannerSystemPrompt(null)),
                missing("E2E Author System-Prompt is required", prompt -> prompt.setE2eAuthorSystemPrompt("")),
                missing("E2E Runner System-Prompt is required", prompt -> prompt.setE2eRunnerSystemPrompt("   ")),
                missing("README Sync System-Prompt is required", prompt -> prompt.setReadmeSyncSystemPrompt(null)),
                missing("i18n Coverage System-Prompt is required",
                        prompt -> prompt.setI18nCoverageSystemPrompt(null)));
    }

    private static Arguments missing(String expectedMessage, Consumer<SystemPrompt> blankOutPrompt) {
        return Arguments.of(expectedMessage, blankOutPrompt);
    }

    private static SystemPrompt baseValidSystemPrompt() {
        SystemPrompt systemPrompt = new SystemPrompt();
        systemPrompt.setName("Custom");
        systemPrompt.setReviewSystemPrompt("review");
        systemPrompt.setReviewAgentSystemPrompt("review-agent");
        systemPrompt.setIssueAgentSystemPrompt("agent");
        systemPrompt.setWriterAgentSystemPrompt("writer");
        systemPrompt.setE2ePlannerSystemPrompt("planner");
        systemPrompt.setE2eAuthorSystemPrompt("author");
        systemPrompt.setE2eRunnerSystemPrompt("runner");
        systemPrompt.setUnitTestAuthorSystemPrompt("unit-test-author");
        systemPrompt.setReadmeSyncSystemPrompt("readme-sync");
        systemPrompt.setI18nCoverageSystemPrompt("i18n-coverage");
        return systemPrompt;
    }

    @Test
    void copyName_skipsNamesThatAreTaken() {
        when(systemPromptRepository.existsByName("Copy of Default")).thenReturn(true);

        assertEquals("Copy of Default (2)", systemPromptService.copyName("Default"));
    }
}
