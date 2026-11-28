package com.personallibrary.model.internal;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import com.personallibrary.model.BatchGateway;
import com.personallibrary.model.GenerationResult;
import com.personallibrary.model.ModelException;
import com.personallibrary.model.ModelProperties;
import com.personallibrary.shared.UuidV7;

/**
 * Batch gateway of the stub vendor: the items are answered when the batch is submitted (each one logs a {@code BATCH}
 * row) but the batch reports completion only after {@code personal-library.models.stub.batch-latency}. Batches live in
 * memory.
 */
@Component
class StubBatchGateway implements BatchGateway {

    private record Stored(Instant completesAt, List<BatchItemResult> results) {
    }

    private final DefaultGenerationGateway generation;
    private final Duration latency;
    private final Map<UUID, Stored> batches = new ConcurrentHashMap<>();

    StubBatchGateway(DefaultGenerationGateway generation, ModelProperties properties) {
        this.generation = generation;
        this.latency = properties.stub().batchLatency();
    }

    @Override
    public BatchHandle submit(List<BatchItem> items) {
        UUID batchId = UuidV7.generate();
        List<BatchItemResult> results = new ArrayList<>();
        for (BatchItem item : items) {
            try {
                GenerationResult result = generation.run(item.call(), "BATCH", null, List.of(), 0, batchId,
                        item.customId());
                results.add(new BatchItemResult(item.customId(), true, result, null));
            } catch (ModelException e) {
                results.add(new BatchItemResult(item.customId(), false, null, e.getMessage()));
            }
        }
        batches.put(batchId, new Stored(Instant.now().plus(latency), List.copyOf(results)));
        return new BatchHandle(batchId, "stub");
    }

    @Override
    public BatchState poll(BatchHandle handle) {
        return stored(handle).completesAt().isAfter(Instant.now()) ? BatchState.IN_PROGRESS : BatchState.COMPLETED;
    }

    @Override
    public List<BatchItemResult> results(BatchHandle handle) {
        if (poll(handle) != BatchState.COMPLETED) {
            throw new ModelException(HttpStatus.CONFLICT, "BATCH_NOT_COMPLETED", "The batch is still in progress");
        }
        return stored(handle).results();
    }

    private Stored stored(BatchHandle handle) {
        Stored stored = batches.get(handle.batchId());
        if (stored == null) {
            throw new ModelException(HttpStatus.NOT_FOUND, "BATCH_NOT_FOUND", "Unknown batch " + handle.batchId());
        }
        return stored;
    }
}
