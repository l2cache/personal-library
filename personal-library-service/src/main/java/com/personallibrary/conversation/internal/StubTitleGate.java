package com.personallibrary.conversation.internal;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Lets a test hold the stub's title call open, to show that the answer does not wait for its conversation's title: while a
 * gate is {@link #close closed}, the stub titles a conversation whose question contains {@code TITLEHOLD} only after
 * {@link #open}. Without a closed gate nothing is held.
 */
public final class StubTitleGate {

    private static volatile CountDownLatch gate;
    private static final AtomicInteger waiting = new AtomicInteger();

    private StubTitleGate() {
    }

    /** From now on, held title calls wait. */
    public static void close() {
        waiting.set(0);
        gate = new CountDownLatch(1);
    }

    /** Lets the held title calls go on. */
    public static void open() {
        CountDownLatch closed = gate;
        if (closed != null) {
            closed.countDown();
        }
    }

    /** How many title calls have reached the closed gate since it was closed. */
    public static int waiting() {
        return waiting.get();
    }

    static void pass() {
        CountDownLatch closed = gate;
        if (closed == null) {
            return;
        }
        waiting.incrementAndGet();
        try {
            closed.await(30, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
