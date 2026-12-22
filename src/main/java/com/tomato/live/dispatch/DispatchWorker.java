package com.tomato.live.dispatch;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "app.dispatch.worker-enabled", havingValue = "true", matchIfMissing = true)
class DispatchWorker {

    private static final Logger log = LoggerFactory.getLogger(DispatchWorker.class);
    private static final int MAX_JOBS_PER_TICK = 200;

    private final DispatchService dispatch;

    DispatchWorker(DispatchService dispatch) {
        this.dispatch = dispatch;
    }

    @Scheduled(fixedDelay = 500)
    void run() {
        try {
            for (int i = 0; i < MAX_JOBS_PER_TICK && dispatch.processNext(); i++) {
                // Each call is its own transaction.
            }
        } catch (RuntimeException e) {
            // The transaction rolled back, so the job is still there for the next tick.
            log.error("Dispatch failed; will retry", e);
        }
    }
}
