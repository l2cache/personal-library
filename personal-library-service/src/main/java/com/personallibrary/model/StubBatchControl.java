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
    private final AtomicInteger failedCancels = new AtomicInteger();
    private final AtomicInteger failedPolls = new AtomicInteger();
    private final AtomicInteger failedResults = new AtomicInteger();
    private final AtomicInteger oversizedResults = new AtomicInteger();
    private final java.util.concurrent.ConcurrentLinkedQueue<Integer> foreign = new java.util.concurrent.ConcurrentLinkedQueue<>();
    private final AtomicReference<Runnable> onSubmit = new AtomicReference<>();
    private final java.util.concurrent.CopyOnWriteArrayList<String> cancelled = new java.util.concurrent.CopyOnWriteArrayList<>();
    private final AtomicReference<Boolean> anonymous = new AtomicReference<>(false);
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

    /** The next {@code n} cancel calls fail like an unreachable vendor; the batch keeps running. */
    public StubBatchControl failNextCancels(int n) {
        failedCancels.set(n);
        return this;
    }

    /** The next {@code n} status checks fail like a vendor that answers a request it does not accept. */
    public StubBatchControl failNextPolls(int n) {
        failedPolls.set(n);
        return this;
    }

    public boolean takeFailedPoll() {
        return take(failedPolls);
    }

    /** The next {@code n} downloads of results fail, while the status says the batch ended. */
    public StubBatchControl failNextResults(int n) {
        failedResults.set(n);
        return this;
    }

    public boolean takeFailedResults() {
        return take(failedResults);
    }

    /** The next {@code n} downloads of results fail as a file larger than the application reads (permanent). */
    public StubBatchControl oversizeNextResults(int n) {
        oversizedResults.set(n);
        return this;
    }

    public boolean takeOversizedResults() {
        return take(oversizedResults);
    }

    /** Listings show batches without telling whose they are, like Anthropic (no batch metadata). */
    public StubBatchControl anonymousCandidates(boolean anonymous) {
        this.anonymous.set(anonymous);
        return this;
    }

    /** A running batch of someone else with {@code requests} requests appears in the vendor's listings. */
    public StubBatchControl addForeignBatch(int requests) {
        foreign.add(requests);
        return this;
    }

    public Integer takeForeignBatch() {
        return foreign.poll();
    }

    /** Runs {@code action} inside every submit, after the vendor took the batch and before the call returns. */
    public StubBatchControl onSubmit(Runnable action) {
        onSubmit.set(action);
        return this;
    }

    public void submitted() {
        Runnable action = onSubmit.get();
        if (action != null) {
            action.run();
        }
    }

    /** The vendor batch ids that received a cancel call that went through, in order. */
    public java.util.List<String> cancelledBatches() {
        return java.util.List.copyOf(cancelled);
    }

    public void cancelled(String id) {
        cancelled.add(id);
    }

    public boolean anonymous() {
        return anonymous.get();
    }

    public boolean takeFailedCancel() {
        return take(failedCancels);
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
        failedCancels.set(0);
        failedPolls.set(0);
        failedResults.set(0);
        oversizedResults.set(0);
        anonymous.set(false);
        onSubmit.set(null);
        cancelled.clear();
        foreign.clear();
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
