package com.personallibrary.knowledge.internal;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

import com.personallibrary.processing.StageContext;

import org.springframework.stereotype.Component;

/**
 * The library-wide stages decide about a book against everything the other books made: two books linked at the same
 * time would each create the concepts the other one names, and two books made ready at the same time would not see each
 * other's overlap. The application is one process, so one lock per kind of work serialises them; the lock is held for
 * the stage's whole run (a stage that waits for a model holds up the next book, which would wait for the same models).
 * A stage that waits for the lock keeps checking that it still owns its job ({@link #acquire}), so a lease that is lost
 * while a long run goes on ends the wait.
 */
@Component
class KnowledgeLocks {

    final ReentrantLock link = new ReentrantLock();
    final ReentrantLock overlap = new ReentrantLock();

    /** Takes the lock, checking every second that the execution still owns its job; the caller unlocks it. */
    static void acquire(ReentrantLock lock, StageContext context) {
        try {
            while (!lock.tryLock(1, TimeUnit.SECONDS)) {
                context.checkActive();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while waiting for another book's knowledge stage", e);
        }
    }
}
