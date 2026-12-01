package com.personallibrary.model.internal;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import com.personallibrary.model.ModelException;
import com.personallibrary.model.ModelProperties;
import com.personallibrary.model.StubBatchControl;
import com.personallibrary.model.TokenUsage;

/**
 * The stub vendor's batch API: deterministic and offline. A submitted batch is answered at once (from the stub
 * responders and hashed embeddings) but reports "in progress" until {@code batch-latency} has passed and it was polled
 * {@code batch-polls} times; {@link StubBatchControl} makes requests or whole batches fail or expire, loses a submit or
 * holds every batch. Like a real vendor it keeps the batch on its side: batches live in memory, so they do not survive a
 * restart of the stub (the application's own state does, and a batch that the stub no longer knows is {@code FAILED}).
 */
@Component
class StubBatchVendor implements BatchVendor {

    private static final class Held {
        final UUID marker;
        final Instant created = Instant.now();
        final Instant endsAt;
        final int pollsNeeded;
        final List<Result> results;
        final int total;
        int polls;
        boolean cancelled;

        Held(UUID marker, Instant endsAt, int pollsNeeded, List<Result> results) {
            this.marker = marker;
            this.endsAt = endsAt;
            this.pollsNeeded = pollsNeeded;
            this.results = results;
            this.total = results.size();
        }
    }

    private final StubVendor stub;
    private final StubBatchControl control;
    private final Duration latency;
    private final int configuredPolls;
    private final int maxRequests;
    private final Map<String, Held> batches = new ConcurrentHashMap<>();

    StubBatchVendor(StubVendor stub, StubBatchControl control, ModelProperties properties) {
        this.stub = stub;
        this.control = control;
        this.latency = properties.stub().batchLatency();
        this.configuredPolls = properties.stub().batchPolls();
        this.maxRequests = properties.stub().batchMaxRequests();
    }

    @Override
    public String key() {
        return StubVendor.KEY;
    }

    @Override
    public boolean supportsGeneration() {
        return true;
    }

    @Override
    public boolean supportsEmbeddings() {
        return true;
    }

    @Override
    public Limits limits() {
        return new Limits(maxRequests, 64L * 1024 * 1024, 50_000);
    }

    @Override
    public long estimateBytes(Spec spec) {
        if (spec.generation() != null) {
            return 200L + spec.generation().user().length() + spec.generation().system().length();
        }
        return 100L + spec.embedding().texts().stream().mapToLong(t -> t.length() + 4).sum();
    }

    @Override
    public Created submit(UUID marker, boolean embeddings, String model, List<Spec> specs) {
        if (control.takeRefusedSubmit()) {
            throw new ModelException(HttpStatus.BAD_GATEWAY, "MODEL_REQUEST_REJECTED",
                    "The stub vendor refuses this batch");
        }
        boolean expire = control.takeExpiredBatch();
        List<Result> results = new ArrayList<>();
        for (Spec spec : specs) {
            results.add(answer(spec, expire));
        }
        if (control.reversed()) {
            java.util.Collections.reverse(results);
        }
        Integer override = control.pollsOverride();
        Held held = new Held(marker, Instant.now().plus(latency), override != null ? override : configuredPolls,
                results);
        String id = "stubbatch_" + UUID.randomUUID();
        batches.put(id, held);
        if (control.takeLostSubmit()) {
            throw new ModelException(HttpStatus.BAD_GATEWAY, "MODEL_CALL_FAILED",
                    "The stub vendor accepted the batch but the answer was lost");
        }
        control.submitted();
        return new Created(id, held.created, Instant.now().plus(Duration.ofHours(24)));
    }

    private Result answer(Spec spec, boolean expire) {
        if (expire || control.takeExpiredRequest()) {
            return new Result(spec.customId(), Outcome.EXPIRED, null, null, TokenUsage.NONE, null, null, "expired",
                    "The stub request expired");
        }
        if (control.takeFailedRequest()) {
            return new Result(spec.customId(), Outcome.ERRORED, null, null, TokenUsage.NONE, null, null,
                    "stub_error", "The stub request failed");
        }
        try {
            if (spec.generation() != null) {
                GenerationVendor.Response response = stub.call(spec.generation());
                return new Result(spec.customId(), Outcome.SUCCEEDED, response.text(), response.finishReason(),
                        response.usage(), response.answeringModel(), null, null, null);
            }
            EmbeddingVendor.Response response = stub.embed(spec.embedding().model(), spec.embedding().dimensions(),
                    spec.embedding().texts(), spec.embedding().purpose());
            return new Result(spec.customId(), Outcome.SUCCEEDED, null, null, response.usage(),
                    response.answeringModel(), response.vectors(), null, null);
        } catch (ModelException e) {
            return new Result(spec.customId(), Outcome.ERRORED, null, null, TokenUsage.NONE, null, null, e.code(),
                    e.getMessage());
        }
    }

    private Held held(String id) {
        Held held = batches.get(id);
        if (held == null) {
            throw new ModelException(HttpStatus.NOT_FOUND, "BATCH_NOT_FOUND", "The stub vendor does not know " + id);
        }
        return held;
    }

    private boolean ended(Held held) {
        return held.cancelled || (!control.held() && !Instant.now().isBefore(held.endsAt)
                && held.polls > held.pollsNeeded);
    }

    @Override
    public Status status(String id) {
        if (control.takeFailedPoll()) {
            throw new ModelException(HttpStatus.BAD_GATEWAY, "MODEL_REQUEST_REJECTED", "stub answered HTTP 307");
        }
        Held held = held(id);
        synchronized (held) {
            held.polls++;
            if (ended(held)) {
                long done = held.results.stream().filter(r -> r.outcome() == Outcome.SUCCEEDED).count();
                return new Status(State.ENDED, (int) done, held.total - (int) done, held.total, null,
                        held.cancelled ? "cancelled" : "ended");
            }
            int done = held.pollsNeeded == 0 ? 0 : held.total * Math.min(held.polls, held.pollsNeeded)
                    / (held.pollsNeeded + 1);
            return new Status(State.IN_PROGRESS, done, 0, held.total, null, "in_progress");
        }
    }

    @Override
    public List<Result> results(String id, boolean embeddings) {
        if (control.takeOversizedResults()) {
            throw new ModelException(HttpStatus.BAD_GATEWAY, "BATCH_RESPONSE_TOO_LARGE",
                    "stub answered more than 64 MB; the answer was not read");
        }
        if (control.takeFailedResults()) {
            throw new ModelException(HttpStatus.BAD_GATEWAY, "MODEL_CALL_FAILED", "stub results download failed");
        }
        Held held = held(id);
        synchronized (held) {
            if (!ended(held)) {
                throw new ModelException(HttpStatus.CONFLICT, "BATCH_NOT_COMPLETED", "The stub batch is not ended");
            }
            if (!held.cancelled) {
                return held.results;
            }
            List<Result> cancelled = new ArrayList<>();
            for (Result r : held.results) {
                cancelled.add(new Result(r.customId(), Outcome.CANCELED, null, null, TokenUsage.NONE, null, null,
                        "canceled", "The stub batch was cancelled"));
            }
            return cancelled;
        }
    }

    @Override
    public void cancel(String id) {
        if (control.takeFailedCancel()) {
            throw new ModelException(HttpStatus.BAD_GATEWAY, "MODEL_CALL_FAILED", "The stub vendor is not answering");
        }
        Held held = held(id);
        synchronized (held) {
            if (!ended(held)) {
                held.cancelled = true;
            }
        }
        control.cancelled(id);
    }

    @Override
    public List<Candidate> find(UUID marker, Instant since) {
        for (Integer requests = control.takeForeignBatch(); requests != null; requests = control.takeForeignBatch()) {
            addForeign(requests);
        }
        List<Candidate> found = new ArrayList<>();
        batches.forEach((id, held) -> {
            if ((held.marker.equals(marker) || control.anonymous()) && !held.created.isBefore(since)) {
                found.add(new Candidate(id, held.created, held.created.plus(Duration.ofHours(24)), !control.anonymous(),
                        held.total));
            }
        });
        return found;
    }

    @Override
    public Optional<Boolean> carries(String vendorBatchId, UUID marker) {
        if (!control.anonymous()) {
            return Optional.empty();
        }
        Held held = batches.get(vendorBatchId);
        if (held == null || !ended(held)) {
            return Optional.empty(); // a running batch's requests cannot be read, like Anthropic's
        }
        return Optional.of(held.marker.equals(marker));
    }

    private void addForeign(int requests) {
        List<Result> results = new ArrayList<>();
        for (int i = 0; i < requests; i++) {
            results.add(new Result("foreign_" + i, Outcome.SUCCEEDED, "x", "stop", TokenUsage.NONE, "stub", null, null,
                    null));
        }
        batches.put("stubbatch_foreign_" + UUID.randomUUID(), new Held(UUID.randomUUID(),
                Instant.now().plus(Duration.ofDays(1)), 1_000_000, results));
    }
}
