package org.remus.giteabot;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

/**
 * Jackson 3 ({@code tools.jackson}) is the only JSON library of the code base. The Maven enforcer
 * keeps Jackson 2 databind off the classpath; this rule is the source-level guard against an IDE
 * auto-import of any Jackson 2 package (databind, core, datatype, module, dataformat, jaxrs, …).
 * Only {@code com.fasterxml.jackson.annotation} is shared by both versions and allowed.
 *
 * <p>Unlike {@link ArchitectureTest} this rule scans test code as well: the auto-import risk is
 * the same there.</p>
 */
@AnalyzeClasses(packages = "org.remus.giteabot")
class NoJackson2ArchitectureTest {

    private static final String JACKSON_2 = "com.fasterxml.jackson";
    private static final String SHARED_ANNOTATIONS = JACKSON_2 + ".annotation";

    @ArchTest
    static final ArchRule no_jackson_2 =
            noClasses().should().dependOnClassesThat(DescribedPredicate.describe(
                    "are Jackson 2 (" + JACKSON_2 + " except " + SHARED_ANNOTATIONS + ")",
                    NoJackson2ArchitectureTest::isJackson2));

    static boolean isJackson2(JavaClass javaClass) {
        String pkg = javaClass.getPackageName();
        return isInPackage(pkg, JACKSON_2) && !isInPackage(pkg, SHARED_ANNOTATIONS);
    }

    private static boolean isInPackage(String pkg, String root) {
        return pkg.equals(root) || pkg.startsWith(root + ".");
    }
}
