package com.personallibrary.model.internal;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

import com.personallibrary.model.BatchGateway;
import com.personallibrary.model.ModelProperties;

/**
 * The thread that follows the batches. It runs {@link BatchGateway#pollDue()} every {@code poll-interval}; what is due
 * (and how often a batch is asked) is decided by the batch rows ({@code next_poll_at}), so a restart or a recreation of
 * the container resumes exactly where the database says. Several processes could run it at once: a batch is reserved
 * with {@code FOR UPDATE SKIP LOCKED}.
 */
@Component
class BatchPoller implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(BatchPoller.class);

    private final BatchGateway batches;
    private final ModelProperties.Batch settings;
    private volatile Thread thread;

    BatchPoller(BatchGateway batches, ModelProperties properties) {
        this.batches = batches;
        this.settings = properties.batch();
    }

    @Override
    public synchronized void start() {
        if (thread != null || !settings.pollerEnabled()) {
            return;
        }
        thread = Thread.ofPlatform().name("batch-poller").daemon().unstarted(this::loop);
        thread.start();
        log.info("Batch poller started (every {})", settings.pollInterval());
    }

    private void loop() {
        while (!Thread.currentThread().isInterrupted()) {
            try {
                batches.pollDue();
                Thread.sleep(settings.pollInterval());
            } catch (InterruptedException e) {
                return;
            } catch (RuntimeException e) {
                log.warn("The batch poller hit an error and goes on: {}", e.toString());
                try {
                    Thread.sleep(settings.pollInterval());
                } catch (InterruptedException interrupted) {
                    return;
                }
            }
        }
    }

    @Override
    public synchronized void stop() {
        Thread running = thread;
        thread = null;
        if (running != null) {
            running.interrupt();
        }
    }

    @Override
    public boolean isRunning() {
        return thread != null;
    }
}
