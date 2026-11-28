package com.personallibrary.model.internal;

import java.nio.ByteBuffer;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.personallibrary.model.BatchGateway;
import com.personallibrary.model.CallContext;
import com.personallibrary.model.EmbeddingGateway;
import com.personallibrary.model.ModelException;
import com.personallibrary.model.ModelProperties;
import com.personallibrary.model.ModelRole;
import com.personallibrary.model.PromptCall;
import com.personallibrary.model.ResolvedModel;
import com.personallibrary.model.TokenUsage;
import com.personallibrary.shared.UuidV7;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Durable batch processing: stores the intent, submits to the vendor, follows the batch until it ends, stores every
 * result and closes the call-log rows. See {@link BatchGateway} for the contract and the documentation topic
 * {@code model/batch.md} for the lifecycle.
 *
 * <p><b>Never losing a paid batch.</b> The batch row (status {@code PREPARED}) is committed before the vendor is called;
 * its id is the marker in the vendor request. When the vendor accepted a submit and the answer (or our commit after it)
 * is lost, the poller finds the batch again by the marker ({@link #reconcile}) and adopts it. Only a batch that never
 * shows at the vendor becomes {@code LOST}, and then its requests are asked again.
 */
@Component
class BatchService implements BatchGateway {

    private static final Logger log = LoggerFactory.getLogger(BatchService.class);

    /** A request ready to go into a batch. */
    private record Prep(Work work, String vendor, String kind, String model, GenerationVendor.Request generation,
            BatchVendor.Embedding embedding, LlmCallEntry entry, String schema, List<String> refs) {
        boolean embeddings() {
            return embedding != null;
        }

        String groupKey() {
            return vendor + "|" + kind + "|" + model;
        }
    }

    private final BatchStore store;
    private final BatchVendors vendors;
    private final DefaultGenerationGateway generation;
    private final DefaultEmbeddingGateway embeddings;
    private final LlmCallLog callLog;
    private final ModelProperties.Batch settings;
    private final JsonMapper json;
    private final TransactionTemplate transaction;

    BatchService(BatchStore store, BatchVendors vendors, DefaultGenerationGateway generation,
            DefaultEmbeddingGateway embeddings, LlmCallLog callLog, ModelProperties properties, JsonMapper json,
            PlatformTransactionManager transactions) {
        this.store = store;
        this.vendors = vendors;
        this.generation = generation;
        this.embeddings = embeddings;
        this.callLog = callLog;
        this.settings = properties.batch();
        this.json = json;
        this.transaction = new TransactionTemplate(transactions);
    }

    // ---------------------------------------------------------------------------------------------------- submit

    @Override
    public boolean supports(Work work) {
        try {
            Prep prep = prepare(work, new Owner(UUID.randomUUID(), "SUPPORTS", UUID.randomUUID()));
            return vendors.find(prep.vendor()).map(v -> prep.embeddings() ? v.supportsEmbeddings()
                    : v.supportsGeneration()).orElse(false);
        } catch (ModelException e) {
            return false;
        }
    }

    @Override
    public List<UUID> submit(Owner owner, List<? extends Work> works) {
        List<Prep> preps = new ArrayList<>();
        for (Work work : works) {
            preps.add(prepare(work, owner));
        }
        Map<String, List<Prep>> groups = new LinkedHashMap<>();
        preps.forEach(p -> groups.computeIfAbsent(p.groupKey(), k -> new ArrayList<>()).add(p));
        List<UUID> ids = new ArrayList<>();
        for (List<Prep> group : groups.values()) {
            Prep first = group.get(0);
            BatchVendor vendor = vendors.find(first.vendor()).filter(v -> first.embeddings() ? v.supportsEmbeddings()
                    : v.supportsGeneration()).orElseThrow(() -> ModelException.unavailable("Vendor " + first.vendor()
                            + " has no batch API for " + (first.embeddings() ? "embeddings" : "generation")));
            for (List<Prep> part : split(vendor, group)) {
                ids.add(submitOne(owner, vendor, part));
            }
        }
        return ids;
    }

    /** Cuts a group into batches within the vendor's limits on requests, bytes and inputs (embedding texts). */
    private List<List<Prep>> split(BatchVendor vendor, List<Prep> group) {
        BatchVendor.Limits limits = vendor.limits();
        List<List<Prep>> parts = new ArrayList<>();
        List<Prep> current = new ArrayList<>();
        long bytes = 0;
        int inputs = 0;
        for (Prep prep : group) {
            long size = vendor.estimateBytes(spec("x".repeat(64), prep));
            int count = prep.embeddings() ? prep.embedding().texts().size() : 1;
            if (!current.isEmpty() && (current.size() >= limits.maxRequests() || bytes + size > limits.maxBytes()
                    || inputs + count > limits.maxInputs())) {
                parts.add(current);
                current = new ArrayList<>();
                bytes = 0;
                inputs = 0;
            }
            current.add(prep);
            bytes += size;
            inputs += count;
        }
        if (!current.isEmpty()) {
            parts.add(current);
        }
        return parts;
    }

    private static BatchVendor.Spec spec(String customId, Prep prep) {
        return prep.embeddings() ? BatchVendor.Spec.of(customId, prep.embedding())
                : BatchVendor.Spec.of(customId, prep.generation());
    }

    private UUID submitOne(Owner owner, BatchVendor vendor, List<Prep> part) {
        Prep first = part.get(0);
        UUID id = UuidV7.generate();
        List<BatchStore.NewItem> items = new ArrayList<>();
        List<BatchVendor.Spec> specs = new ArrayList<>();
        long bytes = 0;
        for (int i = 0; i < part.size(); i++) {
            Prep prep = part.get(i);
            String customId = id + "_" + i;
            prep.entry().batch(id, customId);
            prep.entry().status = "SUBMITTED";
            prep.entry().finishedAt = null;
            items.add(new BatchStore.NewItem(customId, i, prep.work().key(), prep.refs(), prep.schema(),
                    prep.entry().id));
            BatchVendor.Spec spec = spec(customId, prep);
            specs.add(spec);
            bytes += vendor.estimateBytes(spec);
        }
        // 1. the intent, committed before the vendor hears of it
        store.insertPrepared(id, vendor.key(), first.kind(), first.model(), owner.bookId(), owner.stage(),
                owner.traceId(), bytes, settings.preparedGrace(), items);
        part.forEach(p -> callLog.writeQuietly(p.entry()));
        // 2. the vendor
        BatchVendor.Created created;
        try {
            created = vendor.submit(id, first.embeddings(), first.model(), specs);
        } catch (ModelException e) {
            if (refusedByVendor(e)) {
                failBatch(id, e.code() + ": " + e.getMessage());
            }
            throw e; // anything else: the vendor may hold the batch; it stays PREPARED and is reconciled
        } catch (RuntimeException e) {
            throw new ModelException(HttpStatus.BAD_GATEWAY, "MODEL_CALL_FAILED",
                    "The " + vendor.key() + " batch submit failed: " + e.getMessage());
        }
        // 3. the confirmation; if this write is lost the batch stays PREPARED and is adopted by its marker
        Instant now = Instant.now();
        store.markSubmitted(id, created.vendorBatchId(), now,
                created.expiresAt() != null ? created.expiresAt() : now.plus(Duration.ofHours(24)),
                settings.minPoll());
        log.info("Submitted {} batch {} to {} ({} requests, {} bytes) for book {} stage {}", first.kind(), id,
                vendor.key(), part.size(), bytes, owner.bookId(), owner.stage());
        return id;
    }

    private static boolean refusedByVendor(ModelException e) {
        return switch (e.code()) {
            case "VENDOR_AUTH_FAILED", "MODEL_REQUEST_REJECTED", "VENDOR_RATE_LIMITED" -> true;
            default -> false;
        };
    }

    private void failBatch(UUID id, String reason) {
        List<BatchStore.ItemRow> items = store.items(id);
        for (BatchStore.ItemRow item : items) {
            closeRow(item, "ERROR", reason, null, null, null, null, null);
        }
        transaction.executeWithoutResult(t -> store.settle(id, "FAILED", "ERRORED", "batch_failed", reason,
                "failed", reason, false));
    }

    private Prep prepare(Work work, Owner owner) {
        if (work instanceof GenerationWork g) {
            PromptCall call = g.call();
            CallContext context = call.context() == null ? CallContext.of(owner.stage()) : call.context();
            context = new CallContext(owner.traceId(), context.purpose(), owner.bookId(), context.conversationId(),
                    context.messageId(), context.parentCallId());
            String vendorName = call.overrides().vendor() != null ? call.overrides().vendor() : "unknown";
            String modelName = call.overrides().model() != null ? call.overrides().model() : "unknown";
            LlmCallEntry entry = new LlmCallEntry(context, ModelRole.GENERATION, "BATCH",
                    new ResolvedModel(vendorName, modelName, vendorName, modelName, "unresolved", null));
            entry.request.put("promptId", call.promptId());
            entry.request.put("variables", new java.util.TreeSet<>(call.variables().keySet()));
            DefaultGenerationGateway.Prepared prepared = generation.prepare(call, entry, List.of(), 0);
            if (!prepared.request().attachments().isEmpty()) {
                throw new ModelException(HttpStatus.BAD_REQUEST, "MODEL_REQUEST_REJECTED",
                        "A request with attachments cannot go to a batch");
            }
            entry.request.put("system", prepared.request().system());
            entry.request.put("user", prepared.request().user());
            return new Prep(work, prepared.resolved().vendor(), "GENERATION", prepared.resolved().model(),
                    prepared.request(), null, entry, prepared.schema(), List.of());
        }
        EmbeddingWork e = (EmbeddingWork) work;
        DefaultEmbeddingGateway.Resolved resolved = embeddings.resolveForBatch(e.vendor(), e.model());
        CallContext base = e.context() == null ? CallContext.of(owner.stage()) : e.context();
        CallContext context = new CallContext(owner.traceId(), base.purpose(), owner.bookId(), base.conversationId(),
                base.messageId(), base.parentCallId());
        LlmCallEntry entry = new LlmCallEntry(context, ModelRole.EMBEDDINGS, "BATCH", resolved.model());
        entry.parameter("source", resolved.model().source());
        if (resolved.dimensions() != null) {
            entry.parameter("dimensions", resolved.dimensions());
        }
        EmbeddingGateway.Call call = new EmbeddingGateway.Call(e.vendor(), e.model(), e.texts(),
                EmbeddingGateway.Purpose.DOCUMENT, context, e.references());
        entry.request.put("purpose", call.purpose().name());
        entry.request.put("inputCount", call.texts().size());
        entry.request.put("inputs", EmbeddingPayloads.inputs(call));
        return new Prep(work, resolved.model().vendor(), "EMBEDDING", resolved.model().model(), null,
                new BatchVendor.Embedding(resolved.model().model(), resolved.dimensions(), e.texts(),
                        EmbeddingGateway.Purpose.DOCUMENT), entry, null, e.references());
    }

    // ----------------------------------------------------------------------------------------------- read side

    @Override
    public boolean hasUnsettled(UUID bookId, String stage) {
        return store.hasUnsettled(bookId, stage);
    }

    @Override
    public List<Settled> settled(UUID bookId, String stage) {
        List<Settled> result = new ArrayList<>();
        for (BatchStore.Row batch : store.settled(bookId, stage)) {
            List<Item> items = new ArrayList<>();
            for (BatchStore.ItemRow row : store.items(batch.id())) {
                items.add(item(batch, row));
            }
            result.add(new Settled(batch.id(), batch.vendor(), batch.status(), items));
        }
        return result;
    }

    private Item item(BatchStore.Row batch, BatchStore.ItemRow row) {
        ItemStatus status = ItemStatus.valueOf(row.status().equals("PENDING") ? "ERRORED" : row.status());
        GenerationAnswer generated = null;
        EmbeddingAnswer embedded = null;
        if (row.result() != null && (status == ItemStatus.SUCCEEDED || status == ItemStatus.INVALID)) {
            JsonNode node = json.readTree(row.result());
            TokenUsage usage = usage(node.path("usage"));
            if (batch.embeddings()) {
                embedded = new EmbeddingAnswer(decode(node.path("vectors").asString(""),
                        node.path("dimensions").asInt(), node.path("count").asInt()), node.path("dimensions").asInt(),
                        usage, row.llmCallId());
            } else {
                generated = new GenerationAnswer(node.path("text").asString(""), node.path("structured").asString(null),
                        usage, node.path("model").asString(null), node.path("finishReason").asString(null),
                        row.llmCallId());
            }
        }
        return new Item(batch.id(), row.customId(), row.workKey(), status, batch.vendor(), batch.model(), row.refs(),
                row.errorCode(), row.error(), generated, embedded);
    }

    @Override
    public void consume(Collection<UUID> batchIds) {
        store.consume(batchIds);
    }

    @Override
    public List<StageRef> withoutUnsettled(Collection<StageRef> stages) {
        Set<UUID> books = new HashSet<>();
        stages.forEach(s -> books.add(s.bookId()));
        Set<String> busy = new HashSet<>(store.unsettledOwners(books));
        return stages.stream().filter(s -> !busy.contains(s.bookId() + "/" + s.stage())).toList();
    }

    @Override
    public Optional<Progress> progress(UUID bookId, String stage) {
        List<BatchStore.Progress> rows = store.progress(bookId, stage);
        if (rows.isEmpty()) {
            return Optional.empty();
        }
        BatchStore.Progress first = rows.get(0);
        Instant submitted = null;
        Instant expires = null;
        int requests = 0;
        int done = 0;
        int failed = 0;
        String detail = null;
        boolean unsettled = false;
        for (BatchStore.Progress p : rows) {
            requests += p.requests();
            done += p.done();
            failed += p.failed();
            if (p.submittedAt() != null && (submitted == null || p.submittedAt().isBefore(submitted))) {
                submitted = p.submittedAt();
            }
            if (p.expiresAt() != null && (expires == null || p.expiresAt().isBefore(expires))) {
                expires = p.expiresAt();
            }
            unsettled |= p.status().equals("PREPARED") || p.status().equals("SUBMITTED");
            if (detail == null && p.pollError() != null) {
                detail = "The last status check failed: " + p.pollError();
            }
            if (detail == null && p.status().equals("PREPARED")) {
                detail = "Confirming the submit with the vendor";
            }
        }
        return Optional.of(new Progress(first.vendor(), unsettled ? "SUBMITTED" : "ENDED", submitted, expires,
                rows.size(), requests, done, failed, detail));
    }

    // ------------------------------------------------------------------------------------------------- polling

    @Override
    public int pollDue() {
        int total = 0;
        // A backlog is worked off in full: a due batch must not wait behind ten others for the next tick.
        for (int round = 0; round < 50; round++) {
            List<BatchStore.Row> due = store.claimDue(10, Duration.ofMinutes(5));
            due.forEach(this::pollOne);
            total += due.size();
            if (due.size() < 10) {
                break;
            }
        }
        return total;
    }

    private void pollOne(BatchStore.Row batch) {
        try {
            if (batch.status().equals("PREPARED")) {
                reconcile(batch);
            } else {
                poll(batch);
            }
        } catch (RuntimeException e) {
            log.warn("Polling batch {} ({}) failed: {}", batch.id(), batch.vendor(), e.toString());
            String message = e instanceof ModelException m ? m.code() + ": " + m.getMessage() : e.toString();
            store.recordPollError(batch.id(), message, delay(batch.pollCount() + 1));
        }
    }

    /** Pause before the next poll: grows by half each time from {@code min-poll} to {@code max-poll}. */
    Duration delay(int pollCount) {
        double factor = Math.pow(1.5, Math.min(pollCount, 40));
        long millis = (long) Math.min((double) settings.maxPoll().toMillis(), settings.minPoll().toMillis() * factor);
        return Duration.ofMillis(millis);
    }

    private void poll(BatchStore.Row batch) {
        BatchVendor vendor = vendors.find(batch.vendor()).orElse(null);
        if (vendor == null) {
            store.recordPollError(batch.id(), "No client for vendor " + batch.vendor() + " (is its API key set?)",
                    settings.maxPoll());
            return;
        }
        BatchVendor.Status status;
        try {
            status = vendor.status(batch.vendorBatchId());
        } catch (ModelException e) {
            if ("BATCH_NOT_FOUND".equals(e.code())) {
                log.warn("Batch {} is unknown to {} any more", batch.id(), batch.vendor());
                settleWholly(batch, "FAILED", "ERRORED", "batch_not_found",
                        "The vendor does not know this batch any more", "not found");
                return;
            }
            throw e;
        }
        if (status.state() == BatchVendor.State.FAILED) {
            settleWholly(batch, "FAILED", "ERRORED", "batch_failed", "The vendor failed the batch: " + status.detail(),
                    status.detail());
            return;
        }
        if (status.state() == BatchVendor.State.ENDED) {
            List<BatchVendor.Result> results = vendor.results(batch.vendorBatchId(), batch.embeddings());
            applyResults(batch, results, status.detail());
            log.info("Batch {} ({}) ended: {} request(s) answered of {}", batch.id(), batch.vendor(), status.done(),
                    batch.requestCount());
            return;
        }
        Instant expires = status.expiresAt() != null ? status.expiresAt() : batch.expiresAt();
        if (expires != null && Instant.now().isAfter(expires.plus(settings.expiryGrace()))) {
            log.warn("Batch {} is still running {} after its expiry; treating it as expired", batch.id(),
                    settings.expiryGrace());
            try {
                vendor.cancel(batch.vendorBatchId());
            } catch (RuntimeException e) {
                log.debug("Cancel of expired batch {} failed: {}", batch.id(), e.toString());
            }
            settleWholly(batch, "COMPLETED", "EXPIRED", "expired", "The batch did not finish before it expired",
                    "expired");
            return;
        }
        store.recordPoll(batch.id(), status.done(), status.failed(), status.detail(),
                delay(batch.pollCount() + 1));
    }

    /** Ends a batch without results: every request still pending gets the same ending. */
    private void settleWholly(BatchStore.Row batch, String batchStatus, String itemStatus, String code, String error,
            String state) {
        for (BatchStore.ItemRow item : store.items(batch.id())) {
            if (item.status().equals("PENDING")) {
                closeRow(item, itemStatus.equals("CANCELED") ? "CANCELLED" : "ERROR", code + ": " + error, null, null,
                        null, null, null);
            }
        }
        transaction.executeWithoutResult(t -> store.settle(batch.id(), batchStatus, itemStatus, code, error, state,
                batchStatus.equals("FAILED") ? error : null, false));
    }

    private void applyResults(BatchStore.Row batch, List<BatchVendor.Result> results, String state) {
        Map<String, BatchStore.ItemRow> items = new LinkedHashMap<>();
        store.items(batch.id()).forEach(i -> items.put(i.customId(), i));
        List<Runnable> writes = new ArrayList<>();
        for (BatchVendor.Result result : results) {
            BatchStore.ItemRow item = items.get(result.customId());
            if (item == null || !item.status().equals("PENDING")) {
                if (item == null) {
                    log.warn("Batch {} returned a result for an unknown request {}", batch.id(), result.customId());
                }
                continue;
            }
            writes.add(decide(batch, item, result));
        }
        // calls first (idempotent), then the batch in one transaction: a crash in between repeats this method
        transaction.executeWithoutResult(t -> {
            writes.forEach(Runnable::run);
            store.settle(batch.id(), "COMPLETED", "EXPIRED", "no_result", "The vendor returned no result for this "
                    + "request", state, null, false);
        });
        // requests that got no result: close their rows too
        for (BatchStore.ItemRow item : store.items(batch.id())) {
            if (item.llmCallId() != null) {
                closeRow(item, "ERROR", "The vendor returned no result for this request", null, null, null, null,
                        null);
            }
        }
    }

    /** Settles one request: closes its call row now and returns the write of its item for the batch transaction. */
    private Runnable decide(BatchStore.Row batch, BatchStore.ItemRow item, BatchVendor.Result result) {
        String status;
        String code = result.errorCode();
        String error = result.error();
        String resultJson = null;
        String rowStatus;
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("batchId", batch.id());
        response.put("customId", item.customId());
        response.put("vendorBatchId", batch.vendorBatchId());
        Object rowResult = null;
        String text = result.text();
        switch (result.outcome()) {
            case SUCCEEDED -> {
                if (batch.embeddings()) {
                    List<float[]> vectors = result.vectors();
                    if (vectors == null || vectors.size() != item.refs().size()) {
                        status = "ERRORED";
                        code = "bad_vector_count";
                        error = "The vendor answered " + (vectors == null ? 0 : vectors.size()) + " vectors for "
                                + item.refs().size() + " texts";
                        rowStatus = "ERROR";
                    } else {
                        int dimensions = vectors.isEmpty() ? 0 : vectors.get(0).length;
                        Map<String, Object> stored = new LinkedHashMap<>();
                        stored.put("dimensions", dimensions);
                        stored.put("count", vectors.size());
                        stored.put("vectors", encode(vectors));
                        stored.put("usage", usageMap(result.usage()));
                        stored.put("model", result.answeringModel());
                        resultJson = json.writeValueAsString(stored);
                        status = "SUCCEEDED";
                        rowStatus = "SUCCEEDED";
                        response.put("model", result.answeringModel());
                        response.put("count", vectors.size());
                        response.put("dimensions", dimensions);
                        rowResult = Map.of("dimensions", dimensions, "vectors", vectors.size());
                        text = null;
                    }
                } else {
                    List<String> violations = item.outputSchema() == null ? List.of()
                            : violations(item.outputSchema(), text);
                    response.put("finishReason", result.finishReason());
                    Map<String, Object> stored = new LinkedHashMap<>();
                    stored.put("text", text);
                    stored.put("usage", usageMap(result.usage()));
                    stored.put("model", result.answeringModel());
                    stored.put("finishReason", result.finishReason());
                    Map<String, Object> logged = new LinkedHashMap<>();
                    logged.put("finishReason", result.finishReason());
                    if (violations.isEmpty()) {
                        if (item.outputSchema() != null) {
                            stored.put("structured", text);
                            logged.put("structured", true);
                        }
                        status = "SUCCEEDED";
                        rowStatus = "SUCCEEDED";
                    } else {
                        logged.put("structured", false);
                        status = "INVALID";
                        code = "MODEL_OUTPUT_INVALID";
                        error = "The model's answer does not satisfy the output schema: " + String.join("; ",
                                violations);
                        rowStatus = "ERROR";
                    }
                    resultJson = json.writeValueAsString(stored);
                    rowResult = logged;
                }
            }
            case ERRORED -> {
                status = "ERRORED";
                rowStatus = "ERROR";
            }
            case EXPIRED -> {
                status = "EXPIRED";
                rowStatus = "ERROR";
            }
            default -> {
                status = "CANCELED";
                rowStatus = "CANCELLED";
            }
        }
        String rowError = rowStatus.equals("SUCCEEDED") ? null
                : (code == null ? "" : code + ": ") + (error == null ? "" : error);
        closeRow(item, rowStatus, rowError, result.usage(), result.answeringModel(), text, response, rowResult);
        String finalStatus = status;
        String finalCode = code;
        String finalError = error;
        String finalJson = resultJson;
        return () -> store.settleItem(batch.id(), item.customId(), finalStatus, finalCode, finalError, finalJson);
    }

    private void closeRow(BatchStore.ItemRow item, String status, String error, TokenUsage usage,
            String answeringModel, String text, Object response, Object result) {
        if (item.llmCallId() != null) {
            try {
                callLog.settleBatchRow(item.llmCallId(), status, error, usage, answeringModel, text, response, result);
            } catch (RuntimeException e) {
                log.warn("The call row {} of a batch request could not be closed: {}", item.llmCallId(), e.toString());
            }
        }
    }

    private List<String> violations(String schema, String answer) {
        try {
            json.readTree(answer);
        } catch (RuntimeException e) {
            return List.of("the answer is not valid JSON: " + e.getMessage());
        }
        try {
            return OutputSchemaValidator.violations(schema, answer);
        } catch (RuntimeException e) {
            return List.of("the output schema could not be applied: " + e.getMessage());
        }
    }

    // ---------------------------------------------------------------------------------------------- reconcile

    /**
     * A batch whose submit was not confirmed. After the grace period the vendor's batches are searched for our marker:
     * a match is adopted (and polled like any other); no match after the loss threshold, or after the horizon, makes
     * the batch {@code LOST} so that its requests are asked again.
     */
    private void reconcile(BatchStore.Row batch) {
        Instant age = batch.preparedAt();
        Duration waited = Duration.between(age, store.dbNow());
        if (waited.compareTo(settings.preparedGrace()) < 0) {
            store.reschedule(batch.id(), settings.preparedGrace().minus(waited));
            return;
        }
        BatchVendor vendor = vendors.find(batch.vendor()).orElse(null);
        if (vendor == null) {
            store.recordPollError(batch.id(), "No client for vendor " + batch.vendor(),
                    settings.maxPoll());
            return;
        }
        boolean unresolved = false;
        for (BatchVendor.Candidate candidate : vendor.find(batch.id(), batch.preparedAt().minus(Duration.ofMinutes(2)))) {
            if (store.knows(batch.vendor(), candidate.vendorBatchId())) {
                continue;
            }
            Optional<Boolean> ours = candidate.attributed() ? Optional.of(true)
                    : vendor.carries(candidate.vendorBatchId(), batch.id());
            if (ours.isEmpty()) {
                unresolved = true;
            } else if (ours.get()) {
                Instant now = Instant.now();
                if (store.markSubmitted(batch.id(), candidate.vendorBatchId(), candidate.createdAt() != null
                        ? candidate.createdAt() : now, candidate.expiresAt() != null ? candidate.expiresAt()
                                : now.plus(Duration.ofHours(24)), Duration.ZERO)) {
                    log.warn("Batch {} was accepted by {} although the answer was lost; adopted as {}", batch.id(),
                            batch.vendor(), candidate.vendorBatchId());
                }
                return;
            }
        }
        boolean lost = waited.compareTo(settings.reconcileHorizon()) >= 0
                || (!unresolved && waited.compareTo(settings.preparedGrace().multipliedBy(2)) >= 0);
        if (lost) {
            log.warn("Batch {} never reached {}; its requests will be asked again", batch.id(), batch.vendor());
            settleWholly(batch, "LOST", "ERRORED", "submit_lost", "The batch never reached the vendor", "lost");
            return;
        }
        store.reschedule(batch.id(), settings.preparedGrace());
    }

    // ----------------------------------------------------------------------------------------------- abandon

    @Override
    public int abandon(UUID bookId, String stage) {
        int cancelled = 0;
        for (BatchStore.Row batch : store.unsettled(bookId, stage)) {
            BatchVendor vendor = vendors.find(batch.vendor()).orElse(null);
            if (batch.status().equals("SUBMITTED") && vendor != null) {
                try {
                    BatchVendor.Status status = vendor.status(batch.vendorBatchId());
                    if (status.state() == BatchVendor.State.ENDED) {
                        applyResults(batch, vendor.results(batch.vendorBatchId(), batch.embeddings()), status.detail());
                        continue; // finished meanwhile: the stage uses what was paid for
                    }
                } catch (RuntimeException e) {
                    log.warn("Batch {} could not be checked before cancelling: {}", batch.id(), e.toString());
                }
                try {
                    vendor.cancel(batch.vendorBatchId());
                } catch (RuntimeException e) {
                    log.warn("Batch {} could not be cancelled at {}: {}", batch.id(), batch.vendor(), e.toString());
                }
            } else if (vendor != null) {
                try { // a submit that was never confirmed may still be out there
                    for (BatchVendor.Candidate c : vendor.find(batch.id(), batch.preparedAt().minus(Duration.ofMinutes(2)))) {
                        if (c.attributed()) {
                            vendor.cancel(c.vendorBatchId());
                        }
                    }
                } catch (RuntimeException e) {
                    log.warn("The vendor batch of {} could not be looked up: {}", batch.id(), e.toString());
                }
            }
            store.requestCancel(batch.id());
            settleWholly(batch, "CANCELLED", "CANCELED", "canceled", "The owner switched to synchronous indexing",
                    "cancelled");
            store.consume(List.of(batch.id()));
            cancelled++;
        }
        return cancelled;
    }

    // -------------------------------------------------------------------------------------------------- codecs

    static String encode(List<float[]> vectors) {
        int dimensions = vectors.isEmpty() ? 0 : vectors.get(0).length;
        ByteBuffer buffer = ByteBuffer.allocate(vectors.size() * dimensions * 4);
        for (float[] vector : vectors) {
            for (float v : vector) {
                buffer.putFloat(v);
            }
        }
        return Base64.getEncoder().encodeToString(buffer.array());
    }

    static List<float[]> decode(String base64, int dimensions, int count) {
        ByteBuffer buffer = ByteBuffer.wrap(Base64.getDecoder().decode(base64));
        List<float[]> vectors = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            float[] vector = new float[dimensions];
            for (int j = 0; j < dimensions; j++) {
                vector[j] = buffer.getFloat();
            }
            vectors.add(vector);
        }
        return vectors;
    }

    private static Map<String, Object> usageMap(TokenUsage usage) {
        TokenUsage u = usage == null ? TokenUsage.NONE : usage;
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("input", u.input());
        map.put("output", u.output());
        map.put("cacheRead", u.cacheRead());
        map.put("cacheWrite", u.cacheWrite());
        map.put("reasoning", u.reasoning());
        return map;
    }

    private static TokenUsage usage(JsonNode node) {
        return new TokenUsage(integer(node, "input"), integer(node, "output"), integer(node, "cacheRead"),
                integer(node, "cacheWrite"), integer(node, "reasoning"));
    }

    private static Integer integer(JsonNode node, String field) {
        return node.path(field).isNumber() ? node.path(field).asInt() : null;
    }
}
