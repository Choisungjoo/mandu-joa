package com.example.helloworld.job;

import com.example.helloworld.application.retention.RetentionService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Runs {@link RetentionService} on {@code app.retention.cron} (default: daily at 03:30).
 * A failure is recorded by the service in its own transaction (ADR 0004); this class only triggers.
 */
@Component
@ConditionalOnProperty(prefix = "app.retention", name = "enabled", havingValue = "true", matchIfMissing = true)
public class RetentionScheduler {

    private final RetentionService retentionService;

    public RetentionScheduler(RetentionService retentionService) {
        this.retentionService = retentionService;
    }

    @Scheduled(cron = "${app.retention.cron:0 30 3 * * *}")
    public void runRetention() {
        try {
            retentionService.run();
        } catch (RuntimeException e) {
            retentionService.recordFailure(e);
            throw e;
        }
    }
}
