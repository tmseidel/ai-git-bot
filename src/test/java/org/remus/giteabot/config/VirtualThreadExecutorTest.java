package org.remus.giteabot.config;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.remus.giteabot.ai.AiAuditContextClearingTaskDecorator;
import org.remus.giteabot.ai.TestAuditRuns;
import org.remus.giteabot.ai.AuditRun;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.task.TaskExecutionAutoConfiguration;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.task.AsyncTaskExecutor;

import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;

/**
 * The {@code @Async} executor that Spring Boot configures from {@code application.properties} runs
 * tasks on virtual threads (or on its thread pool when they are switched off), and either way
 * applies {@link AiAuditContextClearingTaskDecorator}: a workflow run a task leaves open is closed
 * when the task ends.
 */
class VirtualThreadExecutorTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withInitializer(new ConfigDataApplicationContextInitializer())
            .withConfiguration(AutoConfigurations.of(TaskExecutionAutoConfiguration.class))
            .withUserConfiguration(AiAuditContextClearingTaskDecorator.class);

    @ParameterizedTest(name = "VIRTUAL_THREADS_ENABLED={0}")
    @CsvSource({"'', true", "false, false"})
    void runsAsyncTasksOnTheConfiguredThreads_andClosesARunTheTaskLeftOpen(String enabled, boolean virtual) {
        AuditRun.Sink sink = mock(AuditRun.Sink.class);
        runner.withSystemProperties(enabled.isEmpty() ? new String[0] : new String[] {"VIRTUAL_THREADS_ENABLED=" + enabled})
                .run(context -> {
                    AsyncTaskExecutor executor = context.getBean("applicationTaskExecutor", AsyncTaskExecutor.class);

                    AuditRun leftOpen = executor.submit(() -> {
                        AuditRun run = TestAuditRuns.openUnstored("review", null);
                        run.attach(1L, sink);
                        assertThat(Thread.currentThread().isVirtual()).isEqualTo(virtual);
                        return run;
                    }).get(5, TimeUnit.SECONDS);

                    // The future completes inside the task, just before the decorator clears up.
                    verify(sink, timeout(5000)).runFinished(leftOpen);
                });
    }
}
