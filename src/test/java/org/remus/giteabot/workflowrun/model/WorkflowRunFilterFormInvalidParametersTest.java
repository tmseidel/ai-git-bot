package org.remus.giteabot.workflowrun.model;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** Values the page silently ignores are named, so API callers can refuse them. */
class WorkflowRunFilterFormInvalidParametersTest {

    @Test
    void understoodValuesAreNotReported() {
        WorkflowRunFilterForm form = new WorkflowRunFilterForm();
        form.setState("error");
        form.setFrom("2026-12-01T00:00");
        form.setTo("2026-12-02T00:00:30");
        form.setTz("Europe/Berlin");
        form.setDir("ASC");

        assertThat(form.invalidParameters()).isEmpty();
    }

    @Test
    void eachIgnoredValueIsNamed() {
        WorkflowRunFilterForm form = new WorkflowRunFilterForm();
        form.setState("DONE");
        form.setFrom("yesterday");
        form.setTo("2026-13-01T00:00");
        form.setTz("Mars/Olympus");
        form.setDir("up");

        assertThat(form.invalidParameters()).hasSize(5)
                .anySatisfy(problem -> assertThat(problem).startsWith("state:").contains("DONE"))
                .anySatisfy(problem -> assertThat(problem).startsWith("from:").contains("yesterday"))
                .anySatisfy(problem -> assertThat(problem).startsWith("to:"))
                .anySatisfy(problem -> assertThat(problem).startsWith("tz:").contains("Mars/Olympus"))
                .anySatisfy(problem -> assertThat(problem).startsWith("dir:").contains("up"));
    }
}
