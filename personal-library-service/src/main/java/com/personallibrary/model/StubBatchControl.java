package com.personallibrary.model;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.springframework.stereotype.Component;

/**
 * Switches of the stub vendor's batch API, for tests and the end-to-end stack. The stub batch needs
 * {@code personal-library.models.stub.batch-latency} and {@code batch-polls} polls before it ends; this bean makes the
 * next batches misbehave the way a real vendor can: individual requests fail or expire, a whole batch expires, a submit
 * is accepted by the vendor but never confirmed to us (a lost submit), the vendor refuses the submit, or no batch ends
 * until {@link #release()}. All settings apply to batches submitted after the call.
 */
@Component
public class StubBatchControl {

    private final AtomicInteger failRequests = new AtomicInteger();
    private final AtomicInteger expireRequests = new AtomicInteger();
    private final AtomicInteger expireBatches = new AtomicInteger();
    private final AtomicInteger lostSubmits = new AtomicInteger();
    private final AtomicInteger refusedSubmits = new AtomicInteger();
    private final AtomicReference<Boolean> hold = new AtomicReference<>(false);
    private final AtomicReference<Integer> polls = new AtomicReference<>();
    private final AtomicReference<Boolean> reverse = new AtomicReference<>(false);

    /** The next {@code n} requests (over all batches) end with an error. */
    public StubBatchControl failNextRequests(int n) {
        failRequests.set(n);
        return this;
    }

    /** The next {@code n} requests expire (the vendor did not get to them within its window). */
    public StubBatchControl expireNextRequests(int n) {
        expireRequests.set(n);
        return this;
    }

    /** The next {@code n} batches expire as a whole: every request ends as expired. */
    public StubBatchControl expireNextBatches(int n) {
        expireBatches.set(n);
        return this;
    }

    /** The next {@code n} submits reach the vendor but fail on our side afterwards (a crash or a lost answer). */
    public StubBatchControl loseNextSubmits(int n) {
        lostSubmits.set(n);
        return this;
    }

    /** The next {@code n} submits are refused by the vendor. */
    public StubBatchControl refuseNextSubmits(int n) {
        refusedSubmits.set(n);
        return this;
    }

    /** No batch ends until {@link #release()}. */
    public StubBatchControl hold() {
        hold.set(true);
        return this;
    }

    public StubBatchControl release() {
        hold.set(false);
        return this;
    }

    /** The results of the batches submitted from now on come back in the opposite order (as a real vendor may). */
    public StubBatchControl reverseResults(boolean reverse) {
        this.reverse.set(reverse);
        return this;
    }

    public boolean reversed() {
        return reverse.get();
    }

    /** Polls a batch needs before it ends; overrides the configured value, null restores it. */
    public StubBatchControl pollsBeforeEnd(Integer polls) {
        this.polls.set(polls);
        return this;
    }

    public StubBatchControl reset() {
        failRequests.set(0);
        expireRequests.set(0);
        expireBatches.set(0);
        lostSubmits.set(0);
        refusedSubmits.set(0);
        hold.set(false);
        polls.set(null);
        reverse.set(false);
        return this;
    }

    public boolean held() {
        return hold.get();
    }

    public Integer pollsOverride() {
        return polls.get();
    }

    public boolean takeFailedRequest() {
        return take(failRequests);
    }

    public boolean takeExpiredRequest() {
        return take(expireRequests);
    }

    public boolean takeExpiredBatch() {
        return take(expireBatches);
    }

    public boolean takeLostSubmit() {
        return take(lostSubmits);
    }

    public boolean takeRefusedSubmit() {
        return take(refusedSubmits);
    }

    private static boolean take(AtomicInteger counter) {
        while (true) {
            int current = counter.get();
            if (current <= 0) {
                return false;
            }
            if (counter.compareAndSet(current, current - 1)) {
                return true;
            }
        }
    }
}
