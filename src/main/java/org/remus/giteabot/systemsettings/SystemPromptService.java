package org.remus.giteabot.systemsettings;

import lombok.RequiredArgsConstructor;

import org.remus.giteabot.admin.BotRepository;
import org.remus.giteabot.admin.entity.Bot;
import org.remus.giteabot.systemsettings.entity.SystemPrompt;
import org.remus.giteabot.util.CopyNames;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

@Service
@Transactional
@RequiredArgsConstructor
public class SystemPromptService {

    private final SystemPromptRepository systemPromptRepository;
    private final BotRepository botRepository;

    @Transactional(readOnly = true)
    public List<SystemPrompt> findAll() {
        return systemPromptRepository.findAll();
    }

    @Transactional(readOnly = true)
    public Optional<SystemPrompt> findById(Long id) {
        return systemPromptRepository.findById(id);
    }

    @Transactional(readOnly = true)
    public Optional<SystemPrompt> findDefault() {
        return systemPromptRepository.findByDefaultEntryTrue();
    }

    /** A free {@code "Copy of …"} name for a copy of the prompt entry with the given name. */
    @Transactional(readOnly = true)
    public String copyName(String sourceName) {
        return CopyNames.unique(sourceName, systemPromptRepository::existsByName);
    }

    public SystemPrompt save(SystemPrompt systemPrompt) {
        systemPrompt.setName(requireText(systemPrompt.getName(), "Name").trim());
        requireText(systemPrompt.getReviewSystemPrompt(), "Review System-Prompt");
        requireText(systemPrompt.getReviewAgentSystemPrompt(), "Review-Agent System-Prompt");
        requireText(systemPrompt.getIssueAgentSystemPrompt(), "Issue-Agent System-Prompt");
        requireText(systemPrompt.getWriterAgentSystemPrompt(), "Writer-Agent System-Prompt");
        requireText(systemPrompt.getE2ePlannerSystemPrompt(), "E2E Planner System-Prompt");
        requireText(systemPrompt.getE2eAuthorSystemPrompt(), "E2E Author System-Prompt");
        requireText(systemPrompt.getE2eRunnerSystemPrompt(), "E2E Runner System-Prompt");
        requireText(systemPrompt.getUnitTestAuthorSystemPrompt(), "Unit-Test Author System-Prompt");
        requireText(systemPrompt.getReadmeSyncSystemPrompt(), "README Sync System-Prompt");
        requireText(systemPrompt.getI18nCoverageSystemPrompt(), "i18n Coverage System-Prompt");
        boolean duplicateName = systemPrompt.getId() == null
                ? systemPromptRepository.existsByName(systemPrompt.getName())
                : systemPromptRepository.existsByNameAndIdNot(systemPrompt.getName(), systemPrompt.getId());
        if (duplicateName) {
            throw new IllegalArgumentException("A system prompt with this name already exists");
        }
        if (systemPrompt.isDefaultEntry()) {
            boolean otherDefault = systemPromptRepository.findByDefaultEntryTrue()
                    .filter(existingDefault -> !Objects.equals(existingDefault.getId(), systemPrompt.getId()))
                    .isPresent();
            if (otherDefault) {
                throw new IllegalArgumentException("Only one default system prompt is allowed");
            }
        }
        return systemPromptRepository.save(systemPrompt);
    }

    private static String requireText(String value, String label) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(label + " is required");
        }
        return value;
    }

    public void deleteById(Long id) {
        SystemPrompt systemPrompt = systemPromptRepository.findById(id)
                .orElseThrow(() -> new IllegalArgumentException("System prompt not found"));
        if (systemPrompt.isDefaultEntry()) {
            throw new IllegalStateException("The default system prompt cannot be deleted");
        }
        List<Bot> bots = botRepository.findBySystemPromptId(id);
        if (!bots.isEmpty()) {
            String botNames = bots.stream().map(Bot::getName).toList().toString();
            throw new IllegalStateException("System prompt is used by bot(s): " + botNames);
        }
        systemPromptRepository.delete(systemPrompt);
    }

}
