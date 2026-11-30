package org.remus.giteabot.ai;

import org.springframework.core.task.TaskDecorator;
import org.springframework.lang.NonNull;
import org.springframework.stereotype.Component;

/**
 * Closes a workflow run that an async task left open in the {@link AiAuditContext},
 * so that its end is persisted. When the executor reuses threads
 * ({@code VIRTUAL_THREADS_ENABLED=false}), this also keeps that run from receiving
 * the AI calls of the next task on the same thread. The workflow orchestrators close
 * their runs themselves; this is the safety net.
 *
 * <p>Spring Boot applies {@link TaskDecorator} beans to the application task
 * executor it auto-configures, both the virtual-thread
 * {@code SimpleAsyncTaskExecutor} and the {@code ThreadPoolTaskExecutor}, so
 * declaring it as a {@code @Component} is enough.</p>
 */
@Component
public class AiAuditContextClearingTaskDecorator implements TaskDecorator {

    @Override
    @NonNull
    public Runnable decorate(@NonNull Runnable runnable) {
        return () -> {
            try {
                runnable.run();
            } finally {
                AiAuditContext.clear();
            }
        };
    }
}
