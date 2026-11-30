package com.personallibrary.knowledge.internal;

import java.util.concurrent.locks.ReentrantLock;

import org.springframework.stereotype.Component;

/**
 * The library-wide stages decide about a book against everything the other books made: two books linked at the same
 * time would each create the concepts the other one names, and two books made ready at the same time would not see each
 * other's overlap. The application is one process, so one lock per kind of work serialises them; the lock is held for
 * the stage's whole run (a stage that waits for a model holds up the next book, which would wait for the same models).
 */
@Component
class KnowledgeLocks {

    final ReentrantLock link = new ReentrantLock();
    final ReentrantLock overlap = new ReentrantLock();
}
