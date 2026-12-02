package org.remus.giteabot.agent.tools;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.ConditionEvents;
import com.tngtech.archunit.lang.SimpleConditionEvent;
import org.remus.giteabot.agent.shared.McpTools;
import org.remus.giteabot.agent.tools.model.ToolDefinition;
import org.remus.giteabot.agent.tools.model.ToolDisplayBucket;
import org.remus.giteabot.agent.tools.model.ToolKind;
import org.remus.giteabot.agent.tools.model.ToolRole;
import org.remus.giteabot.ai.model.ToolDescriptor;
import org.remus.giteabot.config.AgentConfigProperties;
import org.remus.giteabot.mcp.McpToolCatalog;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import static com.tngtech.archunit.core.domain.JavaClass.Predicates.belongToAnyOf;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.equivalentTo;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideInAPackage;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

/**
 * Pins the division of responsibilities behind {@link ToolCatalog}. The catalog is the one public
 * entry point and the one Spring bean; each collaborator owns exactly one concern and is reachable
 * only by the classes that need that concern:
 *
 * <ul>
 *   <li>{@link BuiltinToolDefinitions} — what the built-in tools are, one {@link ToolDefinition}
 *       each. Plain data: no configuration, no MCP, no provider model, no Spring.</li>
 *   <li>{@link ToolSchemas} — how a schema is written; used by the declarations and the
 *       descriptor factory only.</li>
 *   <li>{@link ValidationToolDefinitions} — the configured validation tools.</li>
 *   <li>{@link ToolClassifier} — kind, silence and display bucket; the only MCP-name detector.</li>
 *   <li>{@link NativeToolDescriptorFactory} — the only builder of provider descriptors.</li>
 *   <li>{@link LegacyUsageExampleRenderer} — legacy-protocol call examples.</li>
 *   <li>{@link FileTransferRequirements} — configuration the file-transfer tools still need.</li>
 * </ul>
 *
 * <p>Following the repository-wide package schema, the catalog's data types live in
 * {@code agent.tools.model} — {@link ToolDefinition}, {@link ToolKind}, {@link ToolRole} and
 * {@link ToolDisplayBucket}; services, renderers and package-private helpers stay in
 * {@code agent.tools}.</p>
 */
@AnalyzeClasses(packages = "org.remus.giteabot", importOptions = ImportOption.DoNotIncludeTests.class)
class ToolCatalogArchitectureTest {

    private static final String MODEL_PACKAGE = "org.remus.giteabot.agent.tools.model";

    /** The package-private parts behind the facade (the model types are public data, see below). */
    private static final DescribedPredicate<JavaClass> COLLABORATORS = belongToAnyOf(
            BuiltinToolDefinitions.class, ToolSchemas.class,
            ValidationToolDefinitions.class, ToolClassifier.class, NativeToolDescriptorFactory.class,
            LegacyUsageExampleRenderer.class, FileTransferRequirements.class)
            .as("ToolCatalog collaborators");

    private static final DescribedPredicate<JavaClass> FACADE =
            belongToAnyOf(ToolCatalog.class).as("ToolCatalog");

    private static final DescribedPredicate<JavaClass> CATALOG = belongToAnyOf(ToolCatalog.class, ToolDefinition.class)
            .or(COLLABORATORS).as("the tool catalog");

    // ------------------------------------------------------------------ facade

    /** Callers outside the package see only {@link ToolCatalog}; its parts are not API. */
    @ArchTest
    static final ArchRule collaborators_are_package_private =
            classes().that(COLLABORATORS).should().notBePublic()
                    .because("ToolCatalog is the single entry point to the tool taxonomy");

    /** One bean: the collaborators are plain objects the catalog wires itself. */
    @ArchTest
    static final ArchRule collaborators_are_not_spring_managed =
            noClasses().that(COLLABORATORS).should().beAnnotatedWith(Component.class)
                    .orShould().dependOnClassesThat().resideInAPackage("org.springframework..")
                    .because("ToolCatalog is the only Spring bean of the tool catalog");

    /** Collaborators never call back into the facade; the shared vocabulary lives in {@code model}. */
    @ArchTest
    static final ArchRule collaborators_do_not_depend_on_the_facade =
            noClasses().that(COLLABORATORS).should().dependOnClassesThat(FACADE)
                    .because("the facade delegates to its collaborators, not the other way round");

    /** The facade delegates; building JSON schemas is the declarations' and the factory's job. */
    @ArchTest
    static final ArchRule facade_does_not_build_schemas =
            noClasses().that(FACADE).should().dependOnClassesThat(
                            belongToAnyOf(ObjectMapper.class, ObjectNode.class, ToolSchemas.class))
                    .because("schemas are declared in BuiltinToolDefinitions via ToolSchemas");

    // ------------------------------------------------------------------- model

    /** The catalog's data types follow the package schema: records and enums live in {@code model}. */
    @ArchTest
    static final ArchRule catalog_data_types_are_model_types =
            classes().that(belongToAnyOf(ToolDefinition.class, ToolKind.class, ToolRole.class,
                            ToolDisplayBucket.class))
                    .should().resideInAPackage(MODEL_PACKAGE);

    /** No enum or record is left behind in the services package (nested helper types excepted). */
    @ArchTest
    static final ArchRule services_package_holds_no_top_level_data_types =
            classes().that().resideInAPackage("org.remus.giteabot.agent.tools").and().areTopLevelClasses()
                    .should(new ArchCondition<JavaClass>("not be records or enums") {
                        @Override
                        public void check(JavaClass javaClass, ConditionEvents events) {
                            if (javaClass.isRecord() || javaClass.isEnum()) {
                                events.add(SimpleConditionEvent.violated(javaClass, javaClass.getName()
                                        + " is a data type — move it to " + MODEL_PACKAGE));
                            }
                        }
                    });

    @ArchTest
    static final ArchRule model_package_holds_only_data_types =
            classes().that().resideInAPackage(MODEL_PACKAGE).and().areTopLevelClasses()
                    .should(new ArchCondition<JavaClass>("be records or enums") {
                        @Override
                        public void check(JavaClass javaClass, ConditionEvents events) {
                            if (!javaClass.isRecord() && !javaClass.isEnum()) {
                                events.add(SimpleConditionEvent.violated(javaClass, javaClass.getName()
                                        + " is neither a record nor an enum — behaviour stays in agent.tools"));
                            }
                        }
                    });

    /** Model types are data: they never reach back into the facade or its collaborators. */
    @ArchTest
    static final ArchRule model_does_not_depend_on_catalog_logic =
            noClasses().that().resideInAPackage(MODEL_PACKAGE)
                    .should().dependOnClassesThat(FACADE.or(COLLABORATORS));

    // ------------------------------------------------------------- declarations

    /** The declarations are static data: independent of configuration, MCP, providers and Spring. */
    @ArchTest
    static final ArchRule declarations_are_plain_data =
            noClasses().that(belongToAnyOf(BuiltinToolDefinitions.class, ToolDefinition.class, ToolSchemas.class))
                    .should().dependOnClassesThat(resideInAPackage("org.remus.giteabot.config..")
                            .or(resideInAPackage("org.remus.giteabot.mcp.."))
                            .or(resideInAPackage("org.remus.giteabot.ai.."))
                            .or(resideInAPackage("org.remus.giteabot.agent.shared.."))
                            .or(resideInAPackage("org.springframework..")))
                    .because("a tool declaration must not vary with configuration or runtime state");

    @ArchTest
    static final ArchRule schema_dsl_is_used_by_declarations_and_descriptor_factory_only =
            classes().that(belongToAnyOf(ToolSchemas.class)).should().onlyHaveDependentClassesThat(
                    belongToAnyOf(ToolSchemas.class, BuiltinToolDefinitions.class, NativeToolDescriptorFactory.class));

    @ArchTest
    static final ArchRule builtin_definitions_are_read_by_facade_classifier_and_factory_only =
            classes().that(belongToAnyOf(BuiltinToolDefinitions.class, ToolDefinition.class))
                    .should().onlyHaveDependentClassesThat(belongToAnyOf(
                            BuiltinToolDefinitions.class, ToolDefinition.class, ToolCatalog.class,
                            ToolClassifier.class, NativeToolDescriptorFactory.class));

    @ArchTest
    static final ArchRule validation_definitions_are_read_by_facade_classifier_and_factory_only =
            classes().that(belongToAnyOf(ValidationToolDefinitions.class)).should().onlyHaveDependentClassesThat(
                    belongToAnyOf(ValidationToolDefinitions.class, ToolCatalog.class,
                            ToolClassifier.class, NativeToolDescriptorFactory.class));

    // ------------------------------------------------------------------ services

    @ArchTest
    static final ArchRule services_are_used_by_the_facade_only =
            classes().that(belongToAnyOf(ToolClassifier.class, NativeToolDescriptorFactory.class,
                            LegacyUsageExampleRenderer.class, FileTransferRequirements.class))
                    .should().onlyHaveDependentClassesThat(belongToAnyOf(ToolCatalog.class,
                            ToolClassifier.class, NativeToolDescriptorFactory.class,
                            LegacyUsageExampleRenderer.class, FileTransferRequirements.class))
                    .because("each answers one kind of question the facade delegates");

    /** Configuration is read where it decides something: validation tools and file-transfer limits. */
    @ArchTest
    static final ArchRule only_config_aware_parts_read_agent_configuration =
            noClasses().that(CATALOG)
                    .and(DescribedPredicate.not(belongToAnyOf(ToolCatalog.class,
                            ValidationToolDefinitions.class, FileTransferRequirements.class)))
                    .should().dependOnClassesThat(belongToAnyOf(AgentConfigProperties.class));

    /** Provider descriptors and MCP definitions are assembled in one place. */
    @ArchTest
    static final ArchRule only_descriptor_factory_builds_provider_descriptors =
            noClasses().that(CATALOG)
                    .and(DescribedPredicate.not(belongToAnyOf(ToolCatalog.class, NativeToolDescriptorFactory.class)))
                    .should().dependOnClassesThat(belongToAnyOf(ToolDescriptor.class)
                            .or(resideInAPackage("org.remus.giteabot.mcp..")));

    /** The facade only passes the MCP catalog through; it never reads MCP tool definitions. */
    @ArchTest
    static final ArchRule facade_does_not_read_mcp_definitions =
            noClasses().that(FACADE).should().dependOnClassesThat(
                    resideInAPackage("org.remus.giteabot.mcp..")
                            .and(DescribedPredicate.not(equivalentTo(McpToolCatalog.class))));

    /** Classification is the classifier's: it alone recognises an MCP tool name. */
    @ArchTest
    static final ArchRule only_classifier_detects_mcp_tool_names =
            noClasses().that(CATALOG).and(DescribedPredicate.not(belongToAnyOf(ToolClassifier.class)))
                    .should().dependOnClassesThat(belongToAnyOf(McpTools.class));
}
