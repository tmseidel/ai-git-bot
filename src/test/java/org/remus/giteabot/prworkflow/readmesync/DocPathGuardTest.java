package org.remus.giteabot.prworkflow.readmesync;

import org.junit.jupiter.api.Test;
import org.remus.giteabot.util.GlobSet;
import org.remus.giteabot.util.Globs;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DocPathGuardTest {

    private static final GlobSet PATTERNS =
            GlobSet.of(List.of("README.md", "README.*.md", "doc/**/*.md"));

    @Test
    void allowsExactReadme() {
        assertTrue(DocPathGuard.isAllowedDocPath(PATTERNS, "README.md"));
    }

    @Test
    void rejectsNonMarkdownEvenWhenPathMatchesShape() {
        assertFalse(DocPathGuard.isAllowedDocPath(GlobSet.of(List.of("doc/**/*")), "doc/setup/install.txt"));
        assertFalse(DocPathGuard.isAllowedDocPath(PATTERNS, "README.md.bak"));
    }

    @Test
    void rejectsMarkdownOutsideConfiguredScope() {
        // *.md that is not README.md and not under doc/
        assertFalse(DocPathGuard.isAllowedDocPath(PATTERNS, "CONTRIBUTING.md"));
        assertFalse(DocPathGuard.isAllowedDocPath(PATTERNS, "src/notes.md"));
    }

    @Test
    void defaultPatternsSelectTheRootReadmeAndTheDocsTrees() {
        GlobSet defaults = GlobSet.of(Globs.splitList(ReadmeSyncWorkflow.DEFAULT_INCLUDED_FILE_PATTERNS));

        assertTrue(DocPathGuard.isAllowedDocPath(defaults, "README.md"));
        assertTrue(DocPathGuard.isAllowedDocPath(defaults, "README.de.md"));
        assertTrue(DocPathGuard.isAllowedDocPath(defaults, "doc/a/b.md"));
        assertTrue(DocPathGuard.isAllowedDocPath(defaults, "docs/intro.md"));
        assertFalse(DocPathGuard.isAllowedDocPath(defaults, "module/README.md"));
        assertFalse(DocPathGuard.isAllowedDocPath(defaults, "src/doc/a.md"));
    }

    @Test
    void patternsAreCaseSensitiveWhileTheMarkdownCheckIsNot() {
        assertTrue(DocPathGuard.isMarkdown("README.MD"));
        assertFalse(DocPathGuard.isAllowedDocPath(PATTERNS, "README.MD"));
        assertFalse(DocPathGuard.isAllowedDocPath(PATTERNS, "readme.md"));
    }

    @Test
    void emptyPatternsRejectEverything() {
        assertFalse(DocPathGuard.isAllowedDocPath(GlobSet.of(List.of()), "README.md"));
    }

    @Test
    void isMarkdownDetectsBothExtensions() {
        assertTrue(DocPathGuard.isMarkdown("x.md"));
        assertTrue(DocPathGuard.isMarkdown("X.MARKDOWN"));
        assertFalse(DocPathGuard.isMarkdown("x.rst"));
        assertFalse(DocPathGuard.isMarkdown(null));
    }
}
