package io.github.klaillton.starter.cleanup;

import java.time.Duration;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

/** Repeats the cleanup batch. The clock that decides expiry is the job's clock, not the scheduler clock. */
public final class ExpiredRowCleanupScheduler implements DisposableBean {

    static final Duration INTERVAL = Duration.ofHours(1);

    private final ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();

    public ExpiredRowCleanupScheduler(ExpiredRowCleanupJob job) {
        scheduler.setPoolSize(1);
        scheduler.setThreadNamePrefix("idempotency-cleanup-");
        scheduler.setDaemon(true);
        scheduler.setWaitForTasksToCompleteOnShutdown(false);
        scheduler.initialize();
        scheduler.scheduleWithFixedDelay(job::deleteOneBatch, INTERVAL);
    }

    @Override
    public void destroy() {
        scheduler.shutdown();
    }
}
