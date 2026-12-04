package org.remus.giteabot.prworkflow.i18n;

import org.junit.jupiter.api.Test;
import org.remus.giteabot.util.GlobSet;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class I18nPathGuardTest {

    private final GlobSet patterns = GlobSet.of(List.of("messages_*.properties", "i18n/*.json"));

    @Test
    void acceptsPropertiesMatchingPattern() {
        assertThat(I18nPathGuard.isAllowedI18nPath(patterns, "messages_de.properties")).isTrue();
    }

    @Test
    void acceptsJsonMatchingPattern() {
        assertThat(I18nPathGuard.isAllowedI18nPath(patterns, "i18n/fr.json")).isTrue();
    }

    @Test
    void rejectsNonI18nExtension() {
        assertThat(I18nPathGuard.isAllowedI18nPath(patterns, "i18n/notes.txt")).isFalse();
    }

    @Test
    void rejectsOutOfScopePath() {
        assertThat(I18nPathGuard.isAllowedI18nPath(patterns, "src/App.java")).isFalse();
        assertThat(I18nPathGuard.isAllowedI18nPath(patterns, "config/de.json")).isFalse();
    }

    @Test
    void rejectsWhenNoPatterns() {
        assertThat(I18nPathGuard.isAllowedI18nPath(GlobSet.of(List.of()), "messages_de.properties")).isFalse();
    }
}
