package org.remus.giteabot.prworkflow.unittest.tools;

import org.remus.giteabot.prworkflow.unittest.entity.UnitTestSuite;
import org.remus.giteabot.prworkflow.unittest.model.UnitTestFramework;

import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Per-invocation context the {@link UnitTestToolExecutor} needs to write one
 * generated test file into the repository checkout and persist its
 * {@link org.remus.giteabot.prworkflow.unittest.entity.UnitTestCase} row.
 *
 * @param suite        the suite the author agent is populating
 * @param workspace    the repository checkout (PR head branch) — writes are
 *                     sandboxed to stay inside it
 * @param framework    the resolved toolchain (drives the allowed test directories)
 * @param maxTestFiles the workflow's {@code maxTestCases}: how many distinct test files the run
 *                     may write; rewriting a file it already wrote does not count again
 * @param writtenPaths the distinct paths written so far in this run (mutable)
 */
public record UnitTestToolContext(
        UnitTestSuite suite,
        Path workspace,
        UnitTestFramework framework,
        int maxTestFiles,
        Set<String> writtenPaths) {

    public UnitTestToolContext(UnitTestSuite suite, Path workspace, UnitTestFramework framework, int maxTestFiles) {
        this(suite, workspace, framework, maxTestFiles, new LinkedHashSet<>());
    }
}
