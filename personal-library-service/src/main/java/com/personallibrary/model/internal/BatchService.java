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
import java.util.concurrent.ConcurrentHashMap;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.personallibrary.model.BatchGateway;
import com.personallibrary.model.BatchProgressed;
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
import com.personallibrary.shared.SafeText;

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
            BatchVendor.Embedding embedding, LlmCallEntry entry, String schema, List<String> refs,
            EmbeddingGateway.Call call) {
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
    private final ApplicationEventPublisher events;
    /** Batches whose submit call is in flight in this process: the poller must not reconcile or cancel them meanwhile. */
    private final Set<UUID> submitting = ConcurrentHashMap.newKeySet();
    /** Vendor batches already looked at (and found not ours) while reconciling a batch row; kept in memory. */
    private final Map<UUID, Set<String>> rejected = new ConcurrentHashMap<>();

    BatchService(BatchStore store, BatchVendors vendors, DefaultGenerationGateway generation,
            DefaultEmbeddingGateway embeddings, LlmCallLog callLog, ModelProperties properties, JsonMapper json,
            PlatformTransactionManager transactions, ApplicationEventPublisher events) {
        this.store = store;
        this.vendors = vendors;
        this.generation = generation;
        this.embeddings = embeddings;
        this.callLog = callLog;
        this.settings = properties.batch();
        this.json = json;
        this.transaction = new TransactionTemplate(transactions);
        this.events = events;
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
        return cut(vendor.limits(), group, prep -> vendor.estimateBytes(spec("x".repeat(64), prep)),
                prep -> prep.embeddings() ? prep.embedding().texts().size() : 1);
    }

    /**
     * Cuts requests, in order, into parts that each stay within {@code limits}: at most {@code maxRequests} requests,
     * {@code maxBytes} bytes and {@code maxInputs} inputs. A request that exceeds a limit alone goes alone (the vendor
     * refuses it, and says why).
     */
    static <T> List<List<T>> cut(BatchVendor.Limits limits, List<T> items, java.util.function.ToLongFunction<T> bytesOf,
            java.util.function.ToIntFunction<T> inputsOf) {
        List<List<T>> parts = new ArrayList<>();
        List<T> current = new ArrayList<>();
        long bytes = 0;
        long inputs = 0;
        for (T item : items) {
            long size = bytesOf.applyAsLong(item);
            int count = inputsOf.applyAsInt(item);
            if (!current.isEmpty() && (current.size() >= limits.maxRequests() || bytes + size > limits.maxBytes()
                    || inputs + count > limits.maxInputs())) {
                parts.add(current);
                current = new ArrayList<>();
                bytes = 0;
                inputs = 0;
            }
            current.add(item);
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
            prep.entry().request.put(LlmCallEntry.VENDOR_REQUESTS, List.of(loggedPayload(vendor, spec, prep)));
        }
        submitting.add(id); // from here until the confirmation, the poller leaves this row alone
        try {
            // 1. the intent, committed (rows of the batch and its items together) before the vendor hears of it
            long totalBytes = bytes;
            transaction.executeWithoutResult(t -> store.insertPrepared(id, vendor.key(), first.kind(), first.model(),
                    owner.bookId(), owner.stage(), owner.traceId(), totalBytes, settings.preparedGrace(), items));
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
            boolean confirmed = store.markSubmitted(id, created.vendorBatchId(), now,
                    created.expiresAt() != null ? created.expiresAt() : now.plus(Duration.ofHours(24)),
                    settings.minPoll());
            if (confirmed) {
                log.info("Submitted {} batch {} to {} ({} requests, {} bytes) for book {} stage {}", first.kind(), id,
                        vendor.key(), part.size(), bytes, owner.bookId(), owner.stage());
            } else {
                lateSubmit(id, vendor, created);
            }
            return id;
        } finally {
            submitting.remove(id);
        }
    }

    /**
     * The vendor took the batch but the row is no longer PREPARED (it was reconciled to LOST, given up or failed while
     * the call was in flight, possibly by another process). If the row follows this very vendor batch nothing is wrong;
     * otherwise the vendor batch would run and bill unseen, so it is cancelled, and followed until the vendor confirms.
     */
    private void lateSubmit(UUID id, BatchVendor vendor, BatchVendor.Created created) {
        BatchStore.Row row = store.find(id).orElse(null);
        if (row != null && created.vendorBatchId().equals(row.vendorBatchId())) {
            return;
        }
        log.warn("Batch {} was accepted by {} as {} after the row was given up ({}); cancelling it", id, vendor.key(),
                created.vendorBatchId(), row == null ? "gone" : row.status());
        if (store.adoptForCancel(id, created.vendorBatchId())) {
            try {
                vendor.cancel(created.vendorBatchId());
            } catch (RuntimeException e) {
                log.warn("The late batch {} could not be cancelled yet; the poller keeps trying: {}",
                        created.vendorBatchId(), e.toString());
            }
        } else {
            try {
                vendor.cancel(created.vendorBatchId());
            } catch (RuntimeException e) {
                log.error("The orphaned vendor batch {} of {} could not be cancelled: {}", created.vendorBatchId(),
                        vendor.key(), e.toString());
            }
        }
    }

    /** The request as the call log shows it: the vendor's own payload; embedding texts reduced to descriptors. */
    @SuppressWarnings("unchecked")
    private Object loggedPayload(BatchVendor vendor, BatchVendor.Spec spec, Prep prep) {
        Object payload = json.convertValue(vendor.payload(spec), Object.class);
        if (!prep.embeddings() || !(payload instanceof Map<?, ?> map)) {
            return payload;
        }
        Map<String, Object> copy = new LinkedHashMap<>((Map<String, Object>) map);
        Map<String, Object> body = copy.get("body") instanceof Map<?, ?> b
                ? new LinkedHashMap<>((Map<String, Object>) b) : copy;
        if (body.get("input") instanceof List<?> input) {
            List<Object> reduced = new ArrayList<>();
            for (int i = 0; i < input.size(); i++) {
                reduced.add(input.get(i) instanceof String text && i < prep.refs().size()
                        ? EmbeddingPayloads.input(text, prep.refs().get(i)) : input.get(i));
            }
            body.put("input", reduced);
        }
        if (body != copy) {
            copy.put("body", body);
        }
        return copy;
    }

    private static boolean refusedByVendor(ModelException e) {
        return switch (e.code()) {
            case "VENDOR_AUTH_FAILED", "MODEL_REQUEST_REJECTED", "VENDOR_RATE_LIMITED", "BATCH_NOT_AVAILABLE",
                    "VENDOR_REDIRECT_REFUSED" -> true;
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
                    prepared.request(), null, entry, prepared.schema(), List.of(), null);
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
                        EmbeddingGateway.Purpose.DOCUMENT), entry, null, e.references(), call);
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
    public Optional<Tally> tally(UUID bookId, String stage) {
        return store.tally(bookId, stage).map(t -> new Tally(t.vendor(), t.requests(), t.answered()));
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
                detail = p.pollError().startsWith("The key for ") || p.pollError().startsWith(RESULTS_ERROR)
                        ? p.pollError()
                        : "The last status check failed: " + p.pollError();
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
            switch (batch.status()) {
                case "PREPARED" -> reconcile(batch);
                case "CANCEL_PENDING" -> pollCancelPending(batch);
                default -> poll(batch);
            }
        } catch (RuntimeException e) {
            log.warn("Polling batch {} ({}) failed: {}", batch.id(), batch.vendor(), e.toString());
            String message = e instanceof ModelException m ? m.code() + ": " + m.getMessage() : e.toString();
            if (batch.status().equals("SUBMITTED") && batch.expiresAt() != null
                    && Instant.now().isAfter(batch.expiresAt().plus(settings.expiryGrace()))) {
                // A batch that cannot be followed is not asked for ever: past its expiry and the grace its requests
                // count as expired (the stage then goes on or asks the owner), and the last error is kept as the reason.
                log.warn("Batch {} could not be followed until {} after its expiry; treating it as expired", batch.id(),
                        settings.expiryGrace());
                settleWholly(batch, "COMPLETED", "EXPIRED", "expired",
                        "The batch could not be followed before it expired. Last error: " + message, "expired");
            } else {
                // Otherwise the poll is repeated with the usual backoff (from min-poll up to max-poll); the error is
                // stored on the batch row and shown on the book's processing card until a poll succeeds.
                store.recordPollError(batch.id(), message, delay(batch.pollCount() + 1));
            }
        }
        events.publishEvent(new BatchProgressed(batch.bookId()));
    }

    private static final String RESULTS_ERROR = "The results of the finished batch could not be collected, trying again: ";

    /** Pause before the next poll: grows by half each time from {@code min-poll} to {@code max-poll}. */
    Duration delay(int pollCount) {
        double factor = Math.pow(1.5, Math.min(pollCount, 40));
        long millis = (long) Math.min((double) settings.maxPoll().toMillis(), settings.minPoll().toMillis() * factor);
        return Duration.ofMillis(millis);
    }

    private void poll(BatchStore.Row batch) {
        BatchVendor vendor = vendors.find(batch.vendor()).orElse(null);
        if (vendor == null) {
            noClient(batch);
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
            try {
                applyResults(batch, vendor.results(batch.vendorBatchId(), batch.embeddings()), status.detail());
            } catch (RuntimeException e) {
                // The vendor reported the batch ended, so its results exist (and are paid for): a failing download,
                // an unreadable line or a database error is retried with backoff and shown to the owner, never
                // settled as expired.
                log.warn("Collecting the results of ended batch {} ({}) failed: {}", batch.id(), batch.vendor(),
                        e.toString());
                String message = e instanceof ModelException m ? m.code() + ": " + m.getMessage() : e.toString();
                if (e instanceof ModelException m && "BATCH_RESPONSE_TOO_LARGE".equals(m.code())) {
                    // Permanent: the file will not get smaller. Not retried for days and paid for again; the owner is told.
                    log.warn("Batch {} ended but its results file is too large to read; failing it", batch.id());
                    settleWholly(batch, "FAILED", "ERRORED", "results_too_large",
                            "The vendor ended the batch but its results file is larger than this application reads ("
                                    + m.getMessage() + "). Raise personal-library.models.batch.max-result-mb "
                                    + "(and the memory of the service) to read such a file.", "results too large");
                    return;
                }
                // The batch ended no later than its expiry (without one: 24 h after the submit), so its results have
                // been unreadable for at least this long once the bound is past: it is not polled for ever.
                Instant ended = batch.expiresAt() != null ? batch.expiresAt()
                        : batch.submittedAt() != null ? batch.submittedAt().plus(Duration.ofHours(24)) : null;
                if (ended != null && Instant.now().isAfter(ended.plus(settings.resultsGiveUp()))) {
                    // It fails with the last error and the stage asks again.
                    log.warn("Batch {} ended but its results stayed unreadable {} past its expiry; failing it",
                            batch.id(), settings.resultsGiveUp());
                    settleWholly(batch, "FAILED", "ERRORED", "results_unreadable",
                            "The vendor ended the batch but its results could not be read for "
                                    + settings.resultsGiveUp().toDays() + " days after its expiry. Last error: "
                                    + message, "results unreadable");
                    return;
                }
                store.recordPollError(batch.id(), RESULTS_ERROR + message, delay(batch.pollCount() + 1));
                return;
            }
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

    /**
     * The vendor has no client any more (its key was removed): the batch cannot be collected. It is not polled in
     * vain for ever: once it is past its expiry the requests count as expired (and are asked again if the vendor is
     * back), and meanwhile the owner sees why it does not move.
     */
    private void noClient(BatchStore.Row batch) {
        Instant expires = batch.expiresAt();
        if (expires != null && Instant.now().isAfter(expires.plus(settings.expiryGrace()))) {
            log.warn("Batch {} cannot be collected (no client for {}) and is past its expiry; treating it as expired",
                    batch.id(), batch.vendor());
            settleWholly(batch, "COMPLETED", "EXPIRED", "expired", "The batch could not be collected before it expired",
                    "expired");
            return;
        }
        store.recordPollError(batch.id(), "The key for " + batch.vendor() + " is missing \u2014 batch "
                + (batch.vendorBatchId() == null ? batch.id() : batch.vendorBatchId()) + " cannot be collected",
                settings.maxPoll());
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
        String text = item.outputSchema() == null ? ModelOutput.text(result.text())
                : ModelOutput.json(result.text());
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
        response.put("exchanges", List.of(exchange(result, batch.embeddings())));
        String rowError = rowStatus.equals("SUCCEEDED") ? null
                : (code == null ? "" : code + ": ") + (error == null ? "" : error);
        closeRow(item, rowStatus, rowError, result.usage(), result.answeringModel(), text, response, rowResult);
        String finalStatus = status;
        String finalCode = code;
        String finalError = error;
        String finalJson = resultJson;
        return () -> store.settleItem(batch.id(), item.customId(), finalStatus, finalCode, finalError, finalJson);
    }

    /**
     * The vendor's own answer to one request, shaped like the exchanges of an online call ({@code status},
     * {@code body}): the result line as the vendor sent it, embedding vectors reduced to descriptors, cut at the
     * size cap that bounds every stored response body.
     */
    @SuppressWarnings("unchecked")
    private Map<String, Object> exchange(BatchVendor.Result result, boolean embeddings) {
        Map<String, Object> exchange = new LinkedHashMap<>();
        Object raw = result.raw() == null ? null : json.convertValue(result.raw(), Object.class);
        Object body;
        int status = 200;
        if (raw == null) {
            exchange.put("stub", true);
            Map<String, Object> synthetic = new LinkedHashMap<>();
            synthetic.put("custom_id", result.customId());
            synthetic.put("outcome", result.outcome().name());
            synthetic.put("text", result.text());
            synthetic.put("finishReason", result.finishReason());
            synthetic.put("error", result.error());
            body = synthetic;
        } else if (raw instanceof Map<?, ?> line && line.get("response") instanceof Map<?, ?> http) {
            body = http.get("body");
            status = http.get("status_code") instanceof Number n ? n.intValue() : 200;
        } else {
            body = raw;
        }
        exchange.put("attemptCount", 1);
        exchange.put("status", status);
        exchange.put("body", body);
        if (embeddings) {
            exchange = (Map<String, Object>) ((List<?>) EmbeddingPayloads.compact(Map.of("exchanges",
                    List.of(exchange)), null).get("exchanges")).get(0);
        }
        String text = json.writeValueAsString(exchange.get("body"));
        long cap = RawExchange.bodyCap();
        if (text.length() > cap) {
            exchange.put("truncated", true);
            exchange.put("originalBytes", text.length());
            exchange.put("storedBytes", cap);
            exchange.put("body", SafeText.cut(text, (int) cap));
        }
        return exchange;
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
        if (submitting.contains(batch.id())) { // the submit call is still in flight in this process
            store.reschedule(batch.id(), settings.preparedGrace());
            return;
        }
        BatchVendor vendor = vendors.find(batch.vendor()).orElse(null);
        if (vendor == null) {
            if (waited.compareTo(settings.reconcileHorizon()) >= 0) {
                settleWholly(batch, "LOST", "ERRORED", "submit_lost", "The batch never reached the vendor", "lost");
                rejected.remove(batch.id());
            } else {
                store.recordPollError(batch.id(), "The key for " + batch.vendor() + " is missing \u2014 batch "
                        + batch.id() + " cannot be looked for", settings.maxPoll());
            }
            return;
        }
        boolean unresolved = false;
        Set<String> examined = rejected.computeIfAbsent(batch.id(), k -> ConcurrentHashMap.newKeySet());
        for (BatchVendor.Candidate candidate : vendor.find(batch.id(), batch.preparedAt().minus(Duration.ofMinutes(2)))) {
            if (store.knows(batch.vendor(), candidate.vendorBatchId())
                    || examined.contains(candidate.vendorBatchId())) {
                continue;
            }
            Optional<Boolean> ours = candidate.attributed() ? Optional.of(true)
                    : vendor.carries(candidate.vendorBatchId(), batch.id());
            if (ours.isEmpty()) {
                unresolved = true;
            } else if (!ours.get()) {
                examined.add(candidate.vendorBatchId()); // not looked at again for this row
            } else if (ours.get()) {
                rejected.remove(batch.id());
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
            rejected.remove(batch.id());
            return;
        }
        store.reschedule(batch.id(), settings.preparedGrace());
    }

    // ----------------------------------------------------------------------------------------------- abandon

    /**
     * Gives up the outstanding batches of the stage on the owner's decision. What the vendor has ended meanwhile is
     * kept for the stage; the rest is cancelled at the vendor, and a batch whose end the vendor has not confirmed
     * (the cancel call failed, or the vendor is still cancelling) becomes {@code CANCEL_PENDING}: the poller keeps
     * asking until it is terminal, and stores the results if the batch turns out to have completed.
     */
    @Override
    public int abandon(UUID bookId, String stage) {
        int abandoned = 0;
        for (BatchStore.Row batch : store.unsettled(bookId, stage)) {
            BatchVendor vendor = vendors.find(batch.vendor()).orElse(null);
            store.requestCancel(batch.id());
            boolean closed = false;
            if (vendor != null) {
                try {
                    closed = batch.status().equals("SUBMITTED") ? giveUpSubmitted(batch, vendor)
                            : giveUpPrepared(batch, vendor);
                } catch (RuntimeException e) {
                    log.warn("Batch {} could not be cancelled at {} yet: {}", batch.id(), batch.vendor(), e.toString());
                }
            }
            if (!closed) {
                store.markCancelPending(batch.id(), settings.minPoll());
            }
            abandoned++;
        }
        if (abandoned > 0) {
            events.publishEvent(new BatchProgressed(bookId));
        }
        return abandoned;
    }

    @Override
    public int abandonBook(UUID bookId) {
        int abandoned = 0;
        for (String stage : store.unsettledStages(bookId)) {
            abandoned += abandon(bookId, stage);
        }
        return abandoned;
    }

    /** True when the batch is closed (the vendor ended it); false when its end is still to be confirmed. */
    private boolean giveUpSubmitted(BatchStore.Row batch, BatchVendor vendor) {
        for (int attempt = 0; attempt < 2; attempt++) {
            BatchVendor.Status status = vendor.status(batch.vendorBatchId());
            if (status.state() == BatchVendor.State.ENDED) {
                applyResults(batch, vendor.results(batch.vendorBatchId(), batch.embeddings()), status.detail());
                closeIfNothingAnswered(batch.id());
                return true;
            }
            if (status.state() == BatchVendor.State.FAILED) {
                settleWholly(batch, "CANCELLED", "CANCELED", "canceled", "The batch failed at the vendor", "cancelled");
                store.consume(List.of(batch.id()));
                return true;
            }
            if (attempt == 0) {
                vendor.cancel(batch.vendorBatchId());
            }
        }
        return false;
    }

    /**
     * A submit that was never confirmed may still be out there: a batch of ours found at the vendor is cancelled and
     * followed to its end. Never someone else's: a candidate counts as ours when it carries our marker, or, for a
     * vendor that cannot tell before the batch ends, when it has our number of requests and was created after ours.
     */
    private boolean giveUpPrepared(BatchStore.Row batch, BatchVendor vendor) {
        if (submitting.contains(batch.id())) {
            return false; // the submit is in flight here; when it returns it sees that the row was given up
        }
        for (BatchVendor.Candidate c : vendor.find(batch.id(), batch.preparedAt().minus(Duration.ofMinutes(2)))) {
            if (store.knows(batch.vendor(), c.vendorBatchId()) || !isOurs(vendor, batch, c, true).orElse(false)) {
                continue;
            }
            vendor.cancel(c.vendorBatchId());
            return store.adoptForCancel(batch.id(), c.vendorBatchId());
        }
        return false;
    }

    /** Whether a vendor batch is the one a row submitted; empty when that cannot be told yet. */
    private Optional<Boolean> isOurs(BatchVendor vendor, BatchStore.Row batch, BatchVendor.Candidate candidate,
            boolean toCancel) {
        if (candidate.attributed()) {
            return Optional.of(true);
        }
        Optional<Boolean> carries = vendor.carries(candidate.vendorBatchId(), batch.id());
        if (carries.isPresent() || !toCancel) {
            return carries;
        }
        boolean likely = candidate.requests() != null && candidate.requests() == batch.requestCount()
                && candidate.createdAt() != null
                && !candidate.createdAt().isBefore(batch.preparedAt().minus(Duration.ofMinutes(1)));
        return likely ? Optional.of(true) : Optional.empty();
    }

    /** One look at a batch being cancelled: ended (store what it holds), failed or unknown (done), else cancel again. */
    private void pollCancelPending(BatchStore.Row batch) {
        BatchVendor vendor = vendors.find(batch.vendor()).orElse(null);
        if (vendor == null) {
            noClient(batch);
            return;
        }
        if (batch.vendorBatchId() == null) {
            resolveUnconfirmedCancel(batch, vendor);
            return;
        }
        boolean closed;
        try {
            closed = giveUpSubmitted(batch, vendor); // asks for the end, cancels again, asks once more
        } catch (ModelException e) {
            if ("BATCH_NOT_FOUND".equals(e.code())) {
                settleWholly(batch, "CANCELLED", "CANCELED", "canceled", "The vendor does not know this batch any more",
                        "cancelled");
                store.consume(List.of(batch.id()));
                return;
            }
            throw e;
        }
        if (closed) {
            log.info("Batch {} ({}) ended after it was cancelled", batch.id(), batch.vendor());
        } else {
            store.recordPoll(batch.id(), 0, 0, "cancelling", delay(batch.pollCount() + 1));
        }
    }

    /** A cancelled batch whose submit was never confirmed: keep looking for it, then give up like a lost submit. */
    private void resolveUnconfirmedCancel(BatchStore.Row batch, BatchVendor vendor) {
        if (submitting.contains(batch.id())) {
            store.reschedule(batch.id(), settings.preparedGrace());
            return;
        }
        Duration waited = Duration.between(batch.preparedAt(), store.dbNow());
        boolean unresolved = false;
        for (BatchVendor.Candidate c : vendor.find(batch.id(), batch.preparedAt().minus(Duration.ofMinutes(2)))) {
            if (store.knows(batch.vendor(), c.vendorBatchId())) {
                continue;
            }
            Optional<Boolean> ours = isOurs(vendor, batch, c, true);
            if (ours.isEmpty()) {
                unresolved = true;
            } else if (ours.get()) {
                vendor.cancel(c.vendorBatchId());
                store.adoptForCancel(batch.id(), c.vendorBatchId());
                return;
            }
        }
        if (waited.compareTo(settings.reconcileHorizon()) >= 0
                || (!unresolved && waited.compareTo(settings.preparedGrace().multipliedBy(2)) >= 0)) {
            settleWholly(batch, "CANCELLED", "CANCELED", "canceled", "The owner switched to synchronous indexing",
                    "cancelled");
            store.consume(List.of(batch.id()));
            return;
        }
        store.reschedule(batch.id(), settings.preparedGrace());
    }

    /** An ended cancelled batch with no answered request has nothing to give: closed and consumed. */
    private void closeIfNothingAnswered(UUID batchId) {
        boolean answered = store.items(batchId).stream()
                .anyMatch(i -> i.status().equals("SUCCEEDED") || i.status().equals("INVALID"));
        if (!answered) {
            store.closeCancelled(batchId);
        }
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
