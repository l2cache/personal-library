package com.personallibrary.processing.internal;

import java.util.ArrayList;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

/** The polling threads of the job engine; they idle for {@code pollInterval} when no job is due. */
@Component
class JobWorkers implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(JobWorkers.class);

    private final JobEngine engine;
    private final ProcessingProperties properties;
    private final List<Thread> threads = new ArrayList<>();
    private volatile boolean running;

    JobWorkers(JobEngine engine, ProcessingProperties properties) {
        this.engine = engine;
        this.properties = properties;
    }

    @Override
    public synchronized void start() {
        if (running || !properties.workersEnabled()) {
            return;
        }
        running = true;
        engine.resume();
        for (int i = 1; i <= properties.workers(); i++) {
            String owner = engine.newOwner("worker-" + i);
            Thread thread = Thread.ofPlatform().name("processing-worker-" + i).daemon()
                    .unstarted(() -> loop(owner));
            threads.add(thread);
            thread.start();
        }
        log.info("Started {} processing worker(s)", properties.workers());
    }

    private void loop(String owner) {
        while (running) {
            try {
                if (!engine.runOne(owner)) {
                    engine.idle();
                    Thread.sleep(properties.pollInterval());
                }
            } catch (InterruptedException e) {
                return;
            } catch (Throwable e) {
                log.warn("A processing worker hit an error and goes on: {}", e.toString());
                try {
                    Thread.sleep(properties.pollInterval());
                } catch (InterruptedException interrupted) {
                    return;
                }
            }
        }
    }

    @Override
    public synchronized void stop() {
        running = false;
        engine.beginShutdown(); // running stages give their job back instead of failing
        threads.forEach(Thread::interrupt);
        for (Thread thread : threads) {
            try {
                thread.join(5_000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        threads.clear();
    }

    @Override
    public boolean isRunning() {
        return running;
    }
}
