package org.remus.giteabot.prworkflow.config;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.remus.giteabot.issueworkflow.IssueWorkflowRegistry;
import org.remus.giteabot.prworkflow.PrWorkflow;
import org.remus.giteabot.prworkflow.PrWorkflowRegistry;
import org.remus.giteabot.prworkflow.config.entity.WorkflowConfiguration;
import org.remus.giteabot.prworkflow.config.entity.WorkflowSelection;
import org.remus.giteabot.prworkflow.config.model.WorkflowSelectionRow;
import org.remus.giteabot.prworkflow.model.PrWorkflowCategory;
import org.remus.giteabot.prworkflow.model.PrWorkflowContext;
import org.remus.giteabot.prworkflow.model.WorkflowParamField;
import org.remus.giteabot.prworkflow.model.WorkflowParamsSchema;
import org.remus.giteabot.prworkflow.model.WorkflowResult;
import org.springframework.context.support.StaticMessageSource;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class WorkflowSelectionServiceTest {

    @Mock private WorkflowConfigurationRepository configurationRepository;
    @Mock private WorkflowSelectionRepository selectionRepository;

    private final WorkflowParamsValidator paramsValidator = new WorkflowParamsValidator();
    private WorkflowSelectionService service;

    @BeforeEach
    void setUp() {
        PrWorkflowRegistry registry = new PrWorkflowRegistry(
                List.of(new ReviewLike(), new TestsLike(), new BooleanLike()));
        IssueWorkflowRegistry issueRegistry = new IssueWorkflowRegistry(List.of());
        service = new WorkflowSelectionService(configurationRepository, selectionRepository,
                registry, issueRegistry, paramsValidator,
                new WorkflowTextResolver(new StaticMessageSource()));
    }

    @Test
    void saveSelection_validatesParams_andPersistsAsChildRows() {
        WorkflowConfiguration cfg = configuration();
        when(configurationRepository.findById(1L)).thenReturn(Optional.of(cfg));
        when(selectionRepository.findByConfigurationId(1L)).thenReturn(List.of());

        service.saveSelection(1L,
                List.of("tests-like"),
                Map.of("tests-like", Map.of("command", "mvn test", "timeoutSeconds", "42")));

        ArgumentCaptor<Iterable<WorkflowSelection>> captor = ArgumentCaptor.forClass(Iterable.class);
        verify(selectionRepository).deleteByConfigurationId(1L);
        verify(selectionRepository).saveAll(captor.capture());
        WorkflowSelection persisted = captor.getValue().iterator().next();
        assertEquals("tests-like", persisted.getWorkflowKey());
        // canonical form: typed coercion (timeoutSeconds parsed and re-serialised as "42")
        Map<String, String> params = persisted.getParamsMap();
        assertEquals("mvn test", params.get("command"));
        assertEquals("42", params.get("timeoutSeconds"));
    }

    @Test
    void saveSelection_missingRequiredParam_throwsAggregatedError() {
        WorkflowConfiguration cfg = configuration();
        when(configurationRepository.findById(1L)).thenReturn(Optional.of(cfg));
        when(selectionRepository.findByConfigurationId(1L)).thenReturn(List.of());

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> service.saveSelection(1L,
                        List.of("tests-like"),
                        Map.of("tests-like", Map.of("timeoutSeconds", "5"))));
        assertTrue(e.getMessage().contains("Command"));
        verify(selectionRepository, never()).saveAll(any());
    }

    @Test
    void enableWorkflow_addsSelectionWithCanonicalParams() {
        WorkflowConfiguration cfg = configuration();
        when(configurationRepository.findById(1L)).thenReturn(Optional.of(cfg));
        when(selectionRepository.findByConfigurationIdAndWorkflowKey(1L, "review-like"))
                .thenReturn(Optional.empty());

        service.enableWorkflow(1L, "review-like", null);

        ArgumentCaptor<WorkflowSelection> captor = ArgumentCaptor.forClass(WorkflowSelection.class);
        verify(selectionRepository).save(captor.capture());
        assertEquals("review-like", captor.getValue().getWorkflowKey());
        assertTrue(captor.getValue().getParamsMap().isEmpty());
    }

    @Test
    void saveSelection_appliesTheWorkflowsCrossFieldRules() {
        WorkflowConfiguration cfg = configuration();
        when(configurationRepository.findById(1L)).thenReturn(Optional.of(cfg));
        when(selectionRepository.findByConfigurationId(1L)).thenReturn(List.of());

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> pickyService().saveSelection(1L, List.of("picky-like"),
                        Map.of("picky-like", Map.of("level", "forbidden"))));
        assertTrue(e.getMessage().contains("Picky-like"));
        assertTrue(e.getMessage().contains("level 'forbidden' is not allowed"));
        verify(selectionRepository, never()).saveAll(any());
    }

    @Test
    void enableWorkflow_appliesTheWorkflowsCrossFieldRules() {
        WorkflowConfiguration cfg = configuration();
        when(configurationRepository.findById(1L)).thenReturn(Optional.of(cfg));

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> pickyService().enableWorkflow(1L, "picky-like", Map.of("level", "forbidden")));
        assertTrue(e.getMessage().contains("level 'forbidden' is not allowed"));
        verify(selectionRepository, never()).save(any());
    }

    @Test
    void enabledWorkflowKeys_returnsStableOrderByKey() {
        when(selectionRepository.findByConfigurationIdOrderByWorkflowKeyAsc(1L))
                .thenReturn(List.of(selection("review-like"), selection("tests-like")));

        List<String> keys = service.enabledWorkflowKeys(1L);
        assertEquals(List.of("review-like", "tests-like"), keys);
    }

    @Test
    void resolveParams_typedAccordingToSchema() {
        WorkflowSelection sel = new WorkflowSelection();
        sel.setWorkflowKey("tests-like");
        sel.replaceParams(Map.of("command", "mvn", "timeoutSeconds", "42"));
        when(selectionRepository.findByConfigurationIdAndWorkflowKey(1L, "tests-like"))
                .thenReturn(Optional.of(sel));

        Map<String, Object> params = service.resolveParams(1L, "tests-like");
        assertEquals("mvn", params.get("command"));
        assertEquals(42L, params.get("timeoutSeconds"));
    }

    @Test
    void loadAvailableWorkflows_listsRegisteredAndOrphans() {
        WorkflowConfiguration cfg = configuration();
        when(configurationRepository.findById(1L)).thenReturn(Optional.of(cfg));
        WorkflowSelection orphan = new WorkflowSelection();
        orphan.setWorkflowKey("ghost");
        when(selectionRepository.findByConfigurationId(1L)).thenReturn(List.of(orphan));

        List<WorkflowSelectionRow> rows = service.loadAvailableWorkflows(1L);
        // 3 registered + 1 orphan
        assertEquals(4, rows.size());
        assertNotNull(rows.stream().filter(r -> r.workflowKey().equals("ghost")).findFirst().orElseThrow());
    }

    @Test
    void extractWorkflowParams_trueWinsForBooleanOnly_othersTakeLastValue() {
        org.springframework.util.MultiValueMap<String, String> allParams =
                new org.springframework.util.LinkedMultiValueMap<>();
        // Checked boolean: hidden "false" + checkbox "true".
        allParams.add("params.boolean-like.enableFormalReviewDecision", "false");
        allParams.add("params.boolean-like.enableFormalReviewDecision", "true");
        // Non-boolean field submitting duplicate values — last one wins.
        allParams.add("params.boolean-like.mode", "first");
        allParams.add("params.boolean-like.mode", "second");
        // Keys outside the selection and non-param inputs are dropped.
        allParams.add("params.tests-like.command", "mvn test");
        allParams.add("foo", "ignored");

        Map<String, Map<String, String>> extracted =
                service.extractWorkflowParams(allParams, List.of("boolean-like"));

        assertEquals(Map.of("enableFormalReviewDecision", "true", "mode", "second"),
                extracted.get("boolean-like"));
        assertEquals(1, extracted.size());
    }

    @Test
    void extractWorkflowParams_uncheckedBooleanPersistsFalse() {
        org.springframework.util.MultiValueMap<String, String> allParams =
                new org.springframework.util.LinkedMultiValueMap<>();
        // Unchecked boolean: only the hidden "false" is submitted.
        allParams.add("params.boolean-like.enableFormalReviewDecision", "false");

        Map<String, Map<String, String>> extracted =
                service.extractWorkflowParams(allParams, List.of("boolean-like"));

        assertEquals("false", extracted.get("boolean-like").get("enableFormalReviewDecision"));
    }

    private WorkflowConfiguration configuration() {
        WorkflowConfiguration cfg = new WorkflowConfiguration();
        cfg.setId(1L);
        cfg.setName("Default");
        cfg.setDefaultEntry(true);
        return cfg;
    }

    private WorkflowSelection selection(String key) {
        WorkflowSelection s = new WorkflowSelection();
        s.setWorkflowKey(key);
        return s;
    }

    private WorkflowSelectionService pickyService() {
        return new WorkflowSelectionService(configurationRepository, selectionRepository,
                new PrWorkflowRegistry(List.of(new PickyLike())), new IssueWorkflowRegistry(List.of()),
                paramsValidator, new WorkflowTextResolver(new StaticMessageSource()));
    }

    // -------- test workflows --------

    private static final class PickyLike implements PrWorkflow {
        @Override public String key() { return "picky-like"; }
        @Override public String displayName() { return "Picky-like"; }
        @Override public PrWorkflowCategory category() { return PrWorkflowCategory.REVIEW; }
        @Override public WorkflowResult run(PrWorkflowContext context) { return WorkflowResult.skipped("noop"); }
        @Override public WorkflowParamsSchema paramsSchema() {
            return WorkflowParamsSchema.of(new WorkflowParamField("level", "Level",
                    WorkflowParamField.ParamType.STRING, false, null, "Level", List.of()));
        }
        @Override public List<String> validateParams(Map<String, String> params) {
            return "forbidden".equals(params.get("level"))
                    ? List.of("level 'forbidden' is not allowed") : List.of();
        }
    }

    private static final class ReviewLike implements PrWorkflow {
        @Override public String key() { return "review-like"; }
        @Override public String displayName() { return "Review-like"; }
        @Override public PrWorkflowCategory category() { return PrWorkflowCategory.REVIEW; }
        @Override public WorkflowResult run(PrWorkflowContext context) { return WorkflowResult.skipped("noop"); }
    }

    private static final class TestsLike implements PrWorkflow {
        @Override public String key() { return "tests-like"; }
        @Override public String displayName() { return "Tests-like"; }
        @Override public PrWorkflowCategory category() { return PrWorkflowCategory.TESTING; }
        @Override public WorkflowResult run(PrWorkflowContext context) { return WorkflowResult.skipped("noop"); }
        @Override public WorkflowParamsSchema paramsSchema() {
            return WorkflowParamsSchema.of(
                    new WorkflowParamField("command", "Command",
                            WorkflowParamField.ParamType.STRING, true, null, "Test command", List.of()),
                    new WorkflowParamField("timeoutSeconds", "Timeout",
                            WorkflowParamField.ParamType.INTEGER, false, "300", "Timeout in seconds", List.of()));
        }
    }

    private static final class BooleanLike implements PrWorkflow {
        @Override public String key() { return "boolean-like"; }
        @Override public String displayName() { return "Boolean-like"; }
        @Override public PrWorkflowCategory category() { return PrWorkflowCategory.REVIEW; }
        @Override public WorkflowResult run(PrWorkflowContext context) { return WorkflowResult.skipped("noop"); }
        @Override public WorkflowParamsSchema paramsSchema() {
            return WorkflowParamsSchema.of(
                    new WorkflowParamField("enableFormalReviewDecision", "Formal decision",
                            WorkflowParamField.ParamType.BOOLEAN, false, "false", "Toggle", List.of()),
                    new WorkflowParamField("mode", "Mode",
                            WorkflowParamField.ParamType.STRING, false, null, "Mode", List.of()));
        }
    }
}
