package org.remus.giteabot.admin.configexchange;

import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import jakarta.persistence.Entity;
import org.junit.jupiter.api.Test;
import org.remus.giteabot.agent.session.entity.AgentSession;
import org.remus.giteabot.aiusage.entity.AiInteraction;
import org.remus.giteabot.aiusage.entity.AiToolCall;
import org.remus.giteabot.audit.entity.PrAuditEvent;
import org.remus.giteabot.eventhook.entity.EventHookDelivery;
import org.remus.giteabot.learning.feedback.entity.WorkflowFeedback;
import org.remus.giteabot.learning.feedback.entity.WorkflowFeedbackEvent;
import org.remus.giteabot.learning.knowledge.entity.KnowledgeLesson;
import org.remus.giteabot.learning.knowledge.entity.KnowledgeLessonEvidence;
import org.remus.giteabot.learning.knowledge.entity.KnowledgeLessonRevision;
import org.remus.giteabot.learning.knowledge.entity.LearningEvent;
import org.remus.giteabot.learning.knowledge.entity.LessonUsage;
import org.remus.giteabot.prworkflow.config.entity.WorkflowSelection;
import org.remus.giteabot.prworkflow.config.entity.WorkflowSelectionParam;
import org.remus.giteabot.prworkflow.e2e.entity.PrTestCase;
import org.remus.giteabot.prworkflow.e2e.entity.PrTestSuite;
import org.remus.giteabot.prworkflow.entity.PrWorkflowRun;
import org.remus.giteabot.prworkflow.entity.PrWorkflowStep;
import org.remus.giteabot.prworkflow.unittest.entity.UnitTestCase;
import org.remus.giteabot.prworkflow.unittest.entity.UnitTestSuite;
import org.remus.giteabot.review.structured.entity.ReferenceSequence;
import org.remus.giteabot.review.structured.entity.ReviewAssessment;
import org.remus.giteabot.review.structured.entity.ReviewFinding;
import org.remus.giteabot.review.structured.entity.ReviewFindingLocation;
import org.remus.giteabot.review.structured.entity.ReviewFindingResolution;
import org.remus.giteabot.review.structured.entity.ReviewPublication;
import org.remus.giteabot.review.structured.entity.ReviewRecord;
import org.remus.giteabot.review.structured.entity.ReviewToolOperation;
import org.remus.giteabot.review.structured.entity.WorkflowOutput;
import org.remus.giteabot.review.structured.entity.WorkflowOutputSnapshot;
import org.remus.giteabot.reviewquality.entity.PrOutcome;
import org.remus.giteabot.mcpserver.entity.McpAccessToken;
import org.remus.giteabot.mcpserver.entity.McpServerSettings;
import org.remus.giteabot.reviewquality.entity.ReviewQualitySettings;
import org.remus.giteabot.security.entity.CveImpactEntry;
import org.remus.giteabot.security.entity.SecurityScan;
import org.remus.giteabot.security.entity.Vulnerability;
import org.remus.giteabot.security.entity.VulnerabilityOccurrence;
import org.remus.giteabot.session.entity.ConversationMessage;
import org.remus.giteabot.session.entity.ReviewSession;
import org.remus.giteabot.systemsettings.entity.BotToolSelection;
import org.remus.giteabot.systemsettings.entity.McpSelectedTool;
import org.remus.giteabot.workflowrun.entity.WorkflowRun;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Keeps "every configuration entity can be created from a document" true over time.
 *
 * <p>A new {@code @Entity} fails this test until it is either registered in
 * {@link ConfigExchangeRegistry} or listed below with a reason. That is deliberate: the
 * import format has no schema of its own, so the registry is the only place that can
 * silently fall behind the model.</p>
 */
@SpringBootTest
@ActiveProfiles("test")
class ConfigCoverageTest {

    /**
     * Entities that are not importable as a table, with the reason. Anything not listed
     * here and not in the registry is a gap, not a decision.
     */
    private static final Map<Class<?>, String> NOT_A_TABLE = new LinkedHashMap<>();

    static {
        // Children of an importable configuration: created through their parent, which
        // declares the @OneToMany with cascade = ALL.
        NOT_A_TABLE.put(WorkflowSelection.class, "child of workflowConfigurations");
        NOT_A_TABLE.put(WorkflowSelectionParam.class, "child of workflow selections");
        NOT_A_TABLE.put(BotToolSelection.class, "child of botToolConfigurations");
        NOT_A_TABLE.put(McpSelectedTool.class, "child of mcpConfigurations");

        // Runtime output, never configuration.
        NOT_A_TABLE.put(AgentSession.class, "agent conversation state");
        NOT_A_TABLE.put(ConversationMessage.class, "agent conversation state");
        NOT_A_TABLE.put(ReviewSession.class, "review conversation state");
        NOT_A_TABLE.put(PrWorkflowRun.class, "run history");
        NOT_A_TABLE.put(PrWorkflowStep.class, "run history");
        NOT_A_TABLE.put(PrAuditEvent.class, "audit log");
        NOT_A_TABLE.put(PrTestSuite.class, "generated test suites");
        NOT_A_TABLE.put(PrTestCase.class, "generated test suites");
        NOT_A_TABLE.put(UnitTestSuite.class, "generated test suites");
        NOT_A_TABLE.put(UnitTestCase.class, "generated test suites");
        NOT_A_TABLE.put(AiInteraction.class, "usage telemetry");
        NOT_A_TABLE.put(AiToolCall.class, "usage telemetry");
        NOT_A_TABLE.put(WorkflowRun.class, "usage telemetry");
        NOT_A_TABLE.put(EventHookDelivery.class, "delivery log");
        NOT_A_TABLE.put(WorkflowOutput.class, "structured review output");
        NOT_A_TABLE.put(ReviewRecord.class, "structured review draft/final record");
        NOT_A_TABLE.put(ReviewFinding.class, "structured review finding");
        NOT_A_TABLE.put(ReviewFindingLocation.class, "structured review finding location");
        NOT_A_TABLE.put(ReviewFindingResolution.class, "previous finding a follow-up review resolved");
        NOT_A_TABLE.put(ReviewAssessment.class, "structured review assessment");
        NOT_A_TABLE.put(ReviewToolOperation.class, "review tool receipts");
        NOT_A_TABLE.put(ReviewPublication.class, "review publication log");
        NOT_A_TABLE.put(WorkflowOutputSnapshot.class, "supplemental learning evidence");
        NOT_A_TABLE.put(WorkflowFeedback.class, "runtime feedback records");
        NOT_A_TABLE.put(WorkflowFeedbackEvent.class, "runtime feedback history");
        NOT_A_TABLE.put(KnowledgeLesson.class, "runtime lessons (bot/repository knowledge)");
        NOT_A_TABLE.put(KnowledgeLessonRevision.class, "runtime lesson revisions");
        NOT_A_TABLE.put(KnowledgeLessonEvidence.class, "runtime lesson evidence links");
        NOT_A_TABLE.put(LearningEvent.class, "runtime lesson history");
        NOT_A_TABLE.put(LessonUsage.class, "runtime lesson usage records");
        NOT_A_TABLE.put(ReferenceSequence.class, "runtime reference counters");
        NOT_A_TABLE.put(PrOutcome.class, "runtime pull-request outcomes");
        NOT_A_TABLE.put(SecurityScan.class, "uploaded CI vulnerability scans");
        NOT_A_TABLE.put(Vulnerability.class, "vulnerability catalogue built from scans");
        NOT_A_TABLE.put(VulnerabilityOccurrence.class, "findings of uploaded scans");
        NOT_A_TABLE.put(CveImpactEntry.class, "cve-impact comparison results");
        NOT_A_TABLE.put(ReviewQualitySettings.class,
                "estimate assumptions of the Review quality page, edited there");
        NOT_A_TABLE.put(McpServerSettings.class,
                "MCP server switch: opening a data endpoint stays an explicit admin action on System settings");
        NOT_A_TABLE.put(McpAccessToken.class, "per-admin credential, stored only as a hash and shown once");
    }

    @Autowired
    private ConfigExchangeRegistry registry;

    @Test
    void everyEntityIsImportableOrExplicitlyExcluded() {
        Set<Class<?>> importable = registry.tables().stream()
                .map(ConfigTable::type)
                .collect(Collectors.toSet());

        List<String> unaccounted = new ClassFileImporter()
                .importPackages("org.remus.giteabot")
                .stream()
                .filter(type -> type.isAnnotatedWith(Entity.class))
                .map(JavaClass::reflect)
                .filter(type -> !importable.contains(type) && !NOT_A_TABLE.containsKey(type))
                .map(Class::getName)
                .sorted()
                .toList();

        assertTrue(unaccounted.isEmpty(),
                "New @Entity neither importable nor excluded — add a ConfigTable entry in "
                        + "admin/configexchange/ConfigExchangeRegistry or justify it in "
                        + "ConfigCoverageTest.NOT_A_TABLE: " + unaccounted);
    }
}
