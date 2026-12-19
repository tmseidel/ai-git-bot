package org.remus.giteabot;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaMethod;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.ConditionEvents;
import com.tngtech.archunit.lang.SimpleConditionEvent;
import jakarta.persistence.Embeddable;
import jakarta.persistence.Entity;
import jakarta.persistence.MappedSuperclass;
import org.remus.giteabot.workflowrun.WorkflowRunQueryService;
import jakarta.persistence.metamodel.StaticMetamodel;
import org.springframework.data.repository.Repository;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.RestController;

import java.util.concurrent.Future;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.methods;
import static com.tngtech.archunit.library.GeneralCodingRules.NO_CLASSES_SHOULD_ACCESS_STANDARD_STREAMS;
import static com.tngtech.archunit.library.GeneralCodingRules.NO_CLASSES_SHOULD_USE_FIELD_INJECTION;
import static com.tngtech.archunit.library.GeneralCodingRules.NO_CLASSES_SHOULD_USE_JAVA_UTIL_LOGGING;

/**
 * ArchUnit rules that protect the package structure and the Spring/Lombok
 * conventions of the codebase:
 * <ul>
 *   <li>Spring instantiates beans via constructor injection — field injection
 *       is forbidden.</li>
 *   <li>Web entry points ({@code webhook} package, MVC controllers) are a
 *       top layer that no other code depends on.</li>
 *   <li>Shared low-level packages ({@code config}, {@code session}) must not
 *       reach up into feature packages, keeping package scopes intact.</li>
 *   <li>JPA entities live in {@code entity} packages, which hold nothing else except their
 *       generated static metamodel types;
 *       other data types (enums, DTOs, records) live in {@code model} packages.
 *       Neither depends on the services and repositories one level above.</li>
 * </ul>
 */
@AnalyzeClasses(packages = "org.remus.giteabot", importOptions = ImportOption.DoNotIncludeTests.class)
class ArchitectureTest {

    private static final String BASE = "org.remus.giteabot";

    @ArchTest
    static final ArchRule no_field_injection = NO_CLASSES_SHOULD_USE_FIELD_INJECTION;

    @ArchTest
    static final ArchRule no_standard_streams = NO_CLASSES_SHOULD_ACCESS_STANDARD_STREAMS;

    @ArchTest
    static final ArchRule no_java_util_logging = NO_CLASSES_SHOULD_USE_JAVA_UTIL_LOGGING;

    /**
     * An {@code @Async} method returns {@code void} or a {@code Future}. Spring hands the call to an
     * executor and returns {@code null} to the proxy for any other return type: a primitive makes the
     * proxy throw {@code AopInvocationException} in every caller, and an object silently reaches the
     * caller as {@code null}. Keeping the rule mechanical catches the case where an annotation drifts
     * onto the neighbouring method during an edit.
     */
    @ArchTest
    static final ArchRule async_methods_return_void_or_a_future =
            methods().that().areAnnotatedWith(Async.class)
                    .should(new ArchCondition<JavaMethod>("return void or a Future") {
                        @Override
                        public void check(JavaMethod method, ConditionEvents events) {
                            JavaClass returnType = method.getRawReturnType();
                            if (!returnType.isEquivalentTo(void.class)
                                    && !returnType.isAssignableTo(Future.class)) {
                                events.add(SimpleConditionEvent.violated(method,
                                        method.getFullName() + " is @Async and returns "
                                                + returnType.getName()
                                                + " — the async proxy returns null for it, so every caller "
                                                + "gets null or fails with AopInvocationException"));
                            }
                        }
                    });

    /** The {@code webhook} package is an entry-point layer: nothing may depend on it. */
    @ArchTest
    static final ArchRule webhook_package_is_top_layer =
            noClasses().that().resideOutsideOfPackage(BASE + ".webhook")
                    .should().dependOnClassesThat().resideInAPackage(BASE + ".webhook");

    /** MVC controllers are entry points and must not be used by other classes.
     * Classes nested inside a controller (e.g. lambdas capturing {@code this},
     * compiled to synthetic inner classes whose constructor takes the enclosing
     * controller) are exempt — that dependency is compiler-generated. */
    @ArchTest
    static final ArchRule controllers_are_not_depended_upon =
            noClasses()
                    .that(DescribedPredicate.describe("are not nested inside a controller",
                            origin -> !isNestedInsideController(origin)))
                    .should().dependOnClassesThat(
                            DescribedPredicate.describe("are controllers", ArchitectureTest::isController));

    private static boolean isController(JavaClass javaClass) {
        return !javaClass.isAnnotation()
                && (javaClass.isAnnotatedWith(Controller.class)
                || javaClass.isAnnotatedWith(RestController.class));
    }

    private static boolean isNestedInsideController(JavaClass javaClass) {
        var enclosing = javaClass.getEnclosingClass();
        while (enclosing.isPresent()) {
            if (isController(enclosing.get())) {
                return true;
            }
            enclosing = enclosing.get().getEnclosingClass();
        }
        return false;
    }

    /** The {@code config} package is a leaf and must not depend on any feature package. */
    @ArchTest
    static final ArchRule config_package_is_independent =
            noClasses().that().resideInAPackage(BASE + ".config..")
                    .should().dependOnClassesThat()
                    .resideInAnyPackage(BASE + ".admin..", BASE + ".agent..", BASE + ".ai..",
                            BASE + ".mcp..", BASE + ".prworkflow..", BASE + ".repository..",
                            BASE + ".review..", BASE + ".session..", BASE + ".systemsettings..",
                            BASE + ".webhook..");

    /** The {@code session} package may only use the {@code ai} package. */
    @ArchTest
    static final ArchRule session_package_only_uses_ai =
            noClasses().that().resideInAPackage(BASE + ".session..")
                    .should().dependOnClassesThat()
                    .resideInAnyPackage(BASE + ".admin..", BASE + ".agent..", BASE + ".mcp..",
                            BASE + ".prworkflow..", BASE + ".repository..", BASE + ".review..",
                            BASE + ".systemsettings..", BASE + ".webhook..");

    /** Orchestrators own the run's repository coordinates (owner/repo/number),
     * never the repository API surface — repository side effects belong to a
     * dedicated component such as {@code notification.WorkflowRetryNotices}. */
    @ArchTest
    static final ArchRule orchestrators_do_not_use_repository_clients =
            noClasses().that().haveSimpleNameEndingWith("Orchestrator")
                    .should().dependOnClassesThat().resideInAPackage(BASE + ".repository..");

    /** {@code entity} packages hold the JPA entities, {@code model} packages the other data types
     * (enums, records, DTOs); the services and Spring Data repositories working on them live in the
     * parent package. Neither calls back into that layer. */
    @ArchTest
    static final ArchRule model_packages_do_not_use_services_or_daos =
            noClasses().that().resideInAnyPackage(BASE + "..model..", BASE + "..entity..")
                    .should().dependOnClassesThat(DescribedPredicate.describe(
                            "are Spring beans or Spring Data repositories",
                            ArchitectureTest::isBeanOrDao));

    /** Every JPA entity sits in an {@code entity} package. */
    @ArchTest
    static final ArchRule jpa_entities_reside_in_entity_packages =
            classes().that(DescribedPredicate.describe("are JPA entities", ArchitectureTest::isJpaType))
                    .should().resideInAPackage(BASE + "..entity..");

    /** An {@code entity} package holds JPA entities and their static metamodel types only. */
    @ArchTest
    static final ArchRule entity_packages_hold_only_jpa_entities =
            classes().that().resideInAPackage(BASE + "..entity..").and().areTopLevelClasses()
                    .should(new ArchCondition<JavaClass>("be JPA entities or static metamodels") {
                        @Override
                        public void check(JavaClass javaClass, ConditionEvents events) {
                            if (!isJpaType(javaClass) && !javaClass.isAnnotatedWith(StaticMetamodel.class)) {
                                events.add(SimpleConditionEvent.violated(javaClass, javaClass.getName()
                                        + " is not a JPA entity — move it to the sibling model package"));
                            }
                        }
                    });

    private static boolean isJpaType(JavaClass javaClass) {
        return javaClass.isAnnotatedWith(Entity.class)
                || javaClass.isAnnotatedWith(Embeddable.class)
                || javaClass.isAnnotatedWith(MappedSuperclass.class);
    }

    private static boolean isBeanOrDao(JavaClass javaClass) {
        return !javaClass.isAnnotation()
                && (javaClass.isAnnotatedWith(Component.class)
                || javaClass.isMetaAnnotatedWith(Component.class)
                || javaClass.isAssignableTo(Repository.class));
    }

    /**
     * The MCP server for workflow-run usage data is read-only: of the workflow-run and AI-usage
     * features it uses the read side ({@link WorkflowRunQueryService}) and their data types, never
     * a service that records or clears usage, and no Spring Data repository but its own.
     */
    @ArchTest
    static final ArchRule mcp_server_reads_usage_through_the_query_service_only =
            noClasses().that().resideInAPackage(BASE + ".mcpserver..")
                    .should().dependOnClassesThat(DescribedPredicate.describe(
                            "are workflow-run or AI-usage classes other than WorkflowRunQueryService and data types,"
                                    + " or repositories of other features",
                            ArchitectureTest::isForbiddenForTheMcpServer));

    private static boolean isForbiddenForTheMcpServer(JavaClass javaClass) {
        String pkg = javaClass.getPackageName();
        if (!pkg.startsWith(BASE) || pkg.startsWith(BASE + ".mcpserver")) {
            return false;
        }
        if (!javaClass.isAnnotation() && javaClass.isAssignableTo(Repository.class)) {
            return true;
        }
        boolean usageFeature = pkg.startsWith(BASE + ".workflowrun") || pkg.startsWith(BASE + ".aiusage");
        boolean dataType = pkg.endsWith(".model") || pkg.endsWith(".entity");
        return usageFeature && !dataType && !javaClass.isEquivalentTo(WorkflowRunQueryService.class);
    }

    /** The {@code ai} package (incl. its context thread-locals) stays
     * repository-agnostic: the AI layer learns about a pull request or issue
     * only through a sink handed down by the caller, so it never links a
     * provider client or a repository provider package (all of them live
     * below {@code repository}). */
    @ArchTest
    static final ArchRule ai_package_does_not_use_repository_clients =
            noClasses().that().resideInAPackage(BASE + ".ai..")
                    .should().dependOnClassesThat()
                    .resideInAPackage(BASE + ".repository..");
}
