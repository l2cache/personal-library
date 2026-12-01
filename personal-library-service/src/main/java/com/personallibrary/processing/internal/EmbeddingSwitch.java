package com.personallibrary.processing.internal;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.locks.ReentrantLock;

import com.personallibrary.catalog.IndexingProgress;
import com.personallibrary.model.EmbeddingGateway;
import com.personallibrary.model.ModelCapabilities;
import com.personallibrary.model.ModelCatalog;
import com.personallibrary.model.ModelException;
import com.personallibrary.model.ModelRole;
import com.personallibrary.processing.EmbeddingSpace;
import com.personallibrary.processing.EmbeddingSpaces;
import com.personallibrary.processing.SpaceBackfill;
import com.personallibrary.shared.ApiException;
import com.personallibrary.shared.BookId;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Switches the embedding space the library is asked from, without a moment in which a question has nothing to search.
 *
 * <p>{@link #activate} registers the chosen space as {@code BACKFILLING} and queues {@code EMBED} for every book that
 * lacks vectors there; {@code EMBED} then embeds a book in the active and in the filling space, so a book uploaded
 * meanwhile is complete in both. Retrieval, the readiness a card shows and new questions stay on the active space.
 * {@link #advance} ends the switch: when every book that has text is ready in the filling space and every
 * {@link SpaceBackfill} (the concepts) holds its vectors there, the spaces swap in one transaction and the catalog is
 * told the readiness in the new active space. Nothing is deleted: the old space keeps its vectors and index, so
 * switching back embeds only what was added since. Activating the active space while another fills ends that
 * switch (the filling space keeps what it holds).
 *
 * <p>A switch is only ever started by {@link #activate}; a restart, a deploy or an upload does not start one.
 */
@Component
public class EmbeddingSwitch {

    private static final Logger log = LoggerFactory.getLogger(EmbeddingSwitch.class);

    /** Books are looked at again for the filling space at most this often (milliseconds) while idle. */
    private static final long SWEEP_EVERY_MS = 30_000;

    /** How long a request waits for the switch's lock (milliseconds) before it answers that the switch is busy. */
    private static final long LOCK_WAIT_MS = 1_500;

    /**
     * One space the owner can switch to.
     *
     * @param holdsVectors   an INACTIVE space that holds any vector (the delete is offered for it)
     * @param status        ACTIVE, BACKFILLING, INACTIVE (registered, keeps its vectors) or AVAILABLE (never used)
     * @param callable      the model can be called as itself now; false: {@code unavailableReason} says why
     * @param booksReady    books ready for questions in the space; {@code booksTotal} the books with text
     * @param backfill      the progress of the switch while the space is BACKFILLING, else null
     */
    public record EmbeddingSpaceView(String key, String vendor, String model, int dimensions, String status, boolean callable,
            @Schema(nullable = true) String unavailableReason, int booksReady, int booksTotal,
            @Schema(nullable = true) Instant activatedAt, @Schema(nullable = true) EmbeddingBackfillView backfill,
            boolean holdsVectors) {
    }

    /**
     * What a space holds, so the owner sees what deleting it frees; {@code approxBytes} is an estimate (vectors plus the
     * chunk index). Counted on request ({@link #holdings}), not with every overview.
     */
    public record EmbeddingHoldings(long chunkVectors, long conceptVectors, long tagVectors, long approxBytes) {

        static EmbeddingHoldings of(EmbeddingSpaces.Holdings h) {
            return new EmbeddingHoldings(h.chunkVectors(), h.conceptVectors(), h.tagVectors(), h.approxBytes());
        }
    }

    /** The answer to a deletion: what was deleted and the overview after it. */
    public record EmbeddingSpaceDeletion(String key, EmbeddingHoldings deleted, EmbeddingSpacesOverview overview) {
    }

    /**
     * Where a switch stands.
     *
     * @param booksFailed    books whose {@code EMBED} stage is failed (they hold the switch until retried);
     *                       {@code failedBookIds} names the first of them
     * @param tokensToEmbed  estimated tokens of the chunks that still lack a vector in the space
     * @param tokensSpent    input tokens the vendor was sent for this space since the switch began
     * @param problem        why the switch does not advance, null while it does
     */
    public record EmbeddingBackfillView(Instant startedAt, int booksTotal, int booksReady, int booksFailed,
            List<UUID> failedBookIds, long chunksTotal, long chunksEmbedded, long tokensToEmbed, long tokensSpent,
            List<EmbeddingBackfillPart> parts, @Schema(nullable = true) String problem) {
    }

    public record EmbeddingBackfillPart(String name, long done, long total) {
    }

    /**
     * The active space first, then the others; {@code costNote} says what a switch costs.
     *
     * @param activeKey    null only when there is no active space and no embedding model can be resolved
     * @param fellBackFrom the space the active one replaced because that one's model could not be called (its API key
     *                     is missing); null when the owner chose the active space
     * @param problem      why the configured or active embedding model cannot be used, null when it can
     */
    public record EmbeddingSpacesOverview(@Schema(nullable = true) String activeKey,
            @Schema(nullable = true) String backfillingKey, List<EmbeddingSpaceView> spaces, String costNote,
            @Schema(nullable = true) String fellBackFrom, @Schema(nullable = true) String problem) {
    }

    private static final String COST_NOTE = "A switch embeds every chunk of every book and every concept once in the new "
            + "space; the vendor bills these tokens (see tokens to embed and spent). Nothing is embedded again for a "
            + "space that already holds the vectors, and nothing is deleted: the old space stays for switching back.";

    private final EmbeddingSpaces spaces;
    private final EmbeddingGateway gateway;
    private final ModelCatalog catalog;
    private final JobEngine engine;
    private final IndexingProgress books;
    private final EmbeddingStates states;
    private final JdbcTemplate jdbc;
    private final ObjectProvider<SpaceBackfill> parts;
    private final TransactionTemplate transaction;
    private final ReentrantLock lock = new ReentrantLock();
    private final boolean stubProfile;
    private volatile long lastSweep;

    EmbeddingSwitch(EmbeddingSpaces spaces, EmbeddingGateway gateway, ModelCatalog catalog, JobEngine engine,
            IndexingProgress books, EmbeddingStates states, JdbcTemplate jdbc, ObjectProvider<SpaceBackfill> parts,
            PlatformTransactionManager transactionManager,
            @org.springframework.beans.factory.annotation.Value("${personal-library.model-profile:default}") String profile) {
        this.stubProfile = "stub".equals(profile);
        this.spaces = spaces;
        this.gateway = gateway;
        this.catalog = catalog;
        this.engine = engine;
        this.books = books;
        this.states = states;
        this.jdbc = jdbc;
        this.parts = parts;
        this.transaction = new TransactionTemplate(transactionManager);
    }

    @PostConstruct
    void listen() {
        engine.onEmbedJob(() -> advance(false, true));
        engine.onIdle(() -> advance(System.currentTimeMillis() - lastSweep > SWEEP_EVERY_MS, true));
    }

    // ------------------------------------------------------------------------------------------------ the switch

    /**
     * Starts switching to the space of {@code vendor/model}, or ends a switch (the space is the active one), or
     * completes at once when every book is ready there already.
     *
     * @throws ApiException 404 {@code EMBEDDING_SPACE_UNKNOWN} (not an embedding model of the catalog),
     *                      409 {@code EMBEDDING_SPACE_UNAVAILABLE} (it cannot be called as itself: no key)
     */
    public EmbeddingSpacesOverview activate(String vendor, String model) {
        ModelCapabilities caps = catalog.capabilities(vendor, model);
        if (!caps.listed() || !caps.roles().contains(ModelRole.EMBEDDINGS) || caps.dimensions() == null
                || ("stub".equals(vendor) && !stubProfile)) {
            throw new ApiException(HttpStatus.NOT_FOUND, "EMBEDDING_SPACE_UNKNOWN",
                    "No embedding model " + vendor + "/" + model + " in the catalog");
        }
        acquire();
        try {
            EmbeddingSpace active = spaces.active();
            String key = EmbeddingSpace.keyOf(vendor, model);
            if (key.equals(active.key())) {
                spaces.cancelBackfill();
                log.info("Embedding space {} is the active one; a switch under way is ended", key);
                return overview();
            }
            Optional<EmbeddingSpace> filling = spaces.backfilling();
            if (filling.isPresent() && filling.get().key().equals(key)) {
                advance(true, false);
                return overview();
            }
            EmbeddingGateway.ModelInfo info = callable(vendor, model);
            filling.ifPresent(f -> spaces.cancelBackfill());
            EmbeddingSpace target = spaces.register(info);
            spaces.startBackfill(target);
            log.info("Switching the embedding space from {} to {}: every book is embedded there", active.key(), key);
            advance(true, false); // queues the books and swaps at once when all is there; embeds nothing in this request
            return overview();
        } catch (org.springframework.dao.DataIntegrityViolationException e) {
            // a database rule the checks above did not foresee must still be a clear answer, never a 500
            log.warn("The database refused the embedding space {}/{}: {}", vendor, model, e.getMostSpecificCause()
                    .getMessage());
            throw new ApiException(HttpStatus.BAD_REQUEST, "EMBEDDING_SPACE_INVALID",
                    vendor + "/" + model + " cannot be registered as an embedding space");
        } finally {
            lock.unlock();
        }
    }

    /** Ends the switch under way without a swap; the filling space keeps its vectors. */
    public EmbeddingSpacesOverview cancel() {
        acquire();
        try {
            spaces.cancelBackfill();
            return overview();
        } finally {
            lock.unlock();
        }
    }

    /**
     * What the registered space {@code vendor/model} holds now, exactly.
     *
     * @throws ApiException 404 {@code EMBEDDING_SPACE_UNKNOWN} when the space was never registered
     */
    public EmbeddingHoldings holdings(String vendor, String model) {
        String key = EmbeddingSpace.keyOf(vendor, model);
        EmbeddingSpace space = spaces.find(key).orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND,
                "EMBEDDING_SPACE_UNKNOWN", "No embedding space " + key + " is registered, so it holds no vectors"));
        return EmbeddingHoldings.of(spaces.holdings(space));
    }

    /**
     * Deletes everything an INACTIVE space holds (index, vectors, per-book states; see
     * {@link EmbeddingSpaces#deleteVectors}). Holds the switch's lock for the whole deletion, so an activate or a swap of
     * the same space cannot run meanwhile (they answer 409 {@code EMBEDDING_SWITCH_BUSY}); the active space's searches and
     * writes do not use it.
     *
     * @throws ApiException 404 {@code EMBEDDING_SPACE_UNKNOWN}, 409 {@code EMBEDDING_SPACE_ACTIVE},
     *                      {@code EMBEDDING_SPACE_BACKFILLING} or {@code EMBEDDING_SWITCH_BUSY}
     */
    public EmbeddingSpaceDeletion delete(String vendor, String model) {
        acquire();
        try {
            EmbeddingSpaces.Holdings held = spaces.deleteVectors(EmbeddingSpace.keyOf(vendor, model));
            return new EmbeddingSpaceDeletion(EmbeddingSpace.keyOf(vendor, model), EmbeddingHoldings.of(held),
                    overview());
        } finally {
            lock.unlock();
        }
    }

    /**
     * Takes the switch's lock for a request thread, waiting only briefly: a worker may hold it while it embeds a batch
     * of concepts, and a request must not hang behind a vendor call.
     *
     * @throws ApiException 409 {@code EMBEDDING_SWITCH_BUSY}
     */
    private void acquire() {
        try {
            if (lock.tryLock(LOCK_WAIT_MS, java.util.concurrent.TimeUnit.MILLISECONDS)) {
                return;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        throw new ApiException(HttpStatus.CONFLICT, "EMBEDDING_SWITCH_BUSY",
                "The embedding switch is busy embedding a batch; try again in a moment.");
    }

    private EmbeddingGateway.ModelInfo callable(String vendor, String model) {
        EmbeddingGateway.ModelInfo info;
        try {
            info = gateway.resolve(vendor, model);
        } catch (ModelException e) {
            throw new ApiException(HttpStatus.CONFLICT, "EMBEDDING_SPACE_UNAVAILABLE",
                    vendor + "/" + model + " cannot be called: " + e.getMessage());
        }
        if (info.dimensions() > EmbeddingSpaces.MAX_DIMENSIONS) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "EMBEDDING_SPACE_TOO_LARGE",
                    EmbeddingSpaces.tooLarge(vendor + "/" + model, info.dimensions()));
        }
        if (info.substituted()) {
            throw new ApiException(HttpStatus.CONFLICT, "EMBEDDING_SPACE_UNAVAILABLE", vendor + "/" + model
                    + " cannot be called as itself (no API key: " + info.vendor() + "/" + info.model()
                    + " would answer)");
        }
        return info;
    }

    /**
     * Moves a switch along: with {@code sweep}, queues {@code EMBED} again for the books that lack vectors in the filling
     * space; then, when every book is ready there, lets each {@link SpaceBackfill} part embed one batch of what it lacks
     * ({@code embed}; a request thread passes false) and swaps the spaces as soon as all parts are complete. One batch
     * per call keeps a call short and the progress visible; the next call (after an {@code EMBED} job, or an idle
     * worker) takes the next. Does nothing without a switch; one thread at a time (others return at once).
     */
    public void advance(boolean sweep, boolean embed) {
        if (!lock.tryLock()) {
            return;
        }
        try {
            Optional<EmbeddingSpace> filling = spaces.backfilling();
            if (filling.isEmpty()) {
                return;
            }
            EmbeddingSpace target = filling.get();
            if (sweep) {
                lastSweep = System.currentTimeMillis();
                queueBooks(target);
            }
            if (booksNotReady(target) > 0) {
                return;
            }
            boolean complete = true;
            try {
                for (SpaceBackfill part : parts.orderedStream().toList()) {
                    SpaceBackfill.Progress progress = part.progress(target);
                    if (!progress.complete() && embed) {
                        SpaceBackfill.Progress next = part.advance(target);
                        if (next.done() <= progress.done()) {
                            throw new IllegalStateException(part.name() + " made no progress (" + next.done() + " of "
                                    + next.total() + ")");
                        }
                        progress = next;
                        spaces.backfillProblem(target, null);
                    }
                    complete &= progress.complete();
                }
            } catch (RuntimeException e) {
                spaces.backfillProblem(target, "Embedding the concepts in " + target.key() + " failed: "
                        + e.getMessage());
                log.warn("The switch to {} cannot embed its concepts yet: {}", target.key(), e.toString());
                return;
            }
            if (complete) {
                swap(target);
            }
        } catch (RuntimeException e) {
            log.warn("The embedding switch could not advance: {}", e.toString());
        } finally {
            lock.unlock();
        }
    }

    /** Queues the stages of every catalogued book again: {@code EMBED} sees it lacks vectors in the filling space. */
    private void queueBooks(EmbeddingSpace target) {
        Set<UUID> lacking = new HashSet<>(jdbc.queryForList("""
                SELECT cs.book_id FROM chunk_set cs WHERE cs.chunk_count > 0 AND NOT EXISTS (
                    SELECT 1 FROM book_embedding_state b WHERE b.book_id = cs.book_id AND b.space_id = ?
                      AND b.ready_at IS NOT NULL)""", UUID.class, target.id()));
        for (var book : books.catalogReadyBooks()) {
            if (lacking.contains(book.bookId().value())) {
                try {
                    engine.enqueue(book.bookId(), book.indexingMode());
                } catch (RuntimeException e) {
                    log.warn("Book {} could not be queued for the switch: {}", book.bookId(), e.toString());
                }
            }
        }
    }

    private long booksNotReady(EmbeddingSpace target) {
        return jdbc.queryForObject("""
                SELECT count(*) FROM chunk_set cs WHERE cs.chunk_count > 0 AND NOT EXISTS (
                    SELECT 1 FROM book_embedding_state b WHERE b.book_id = cs.book_id AND b.space_id = ?
                      AND b.ready_at IS NOT NULL)""", Long.class, target.id());
    }

    private void swap(EmbeddingSpace target) {
        List<UUID> chunked = jdbc.queryForList("SELECT book_id FROM chunk_set", UUID.class);
        try {
            transaction.executeWithoutResult(status -> {
                spaces.promote(target);
                for (UUID book : chunked) {
                    states.publish(jdbc, new BookId(book), target);
                }
            });
        } catch (IllegalStateException e) {
            log.info("The switch to {} ended before it could swap: {}", target.key(), e.getMessage());
            return;
        }
        log.info("Embedding space {} is the active one now", target.key());
    }

    /** Called at startup: a switch that was complete when the application stopped is finished. */
    void resume() {
        advance(true, true);
    }

    // ------------------------------------------------------------------------------------------------ the view

    /** Every embedding model of the catalog as a space, with its state and, for the filling one, the progress. */
    public EmbeddingSpacesOverview overview() {
        Optional<EmbeddingSpace> active;
        String problem = null;
        try {
            active = Optional.of(spaces.active());
        } catch (RuntimeException e) {
            // no embedding model can be resolved: show what is stored, and why it cannot be used
            active = spaces.current();
            problem = e.getMessage();
        }
        int activeId = active.map(EmbeddingSpace::id).orElse(-1);
        Optional<EmbeddingSpace> filling = spaces.backfilling();
        int total = jdbc.queryForObject("SELECT count(*)::int FROM chunk_set WHERE chunk_count > 0", Integer.class);
        List<EmbeddingSpaceView> views = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (EmbeddingSpace space : spaces.all()) {
            seen.add(space.key());
            views.add(view(space, status(space, activeId, filling), total));
        }
        for (ModelCapabilities caps : catalog.all()) {
            String key = EmbeddingSpace.keyOf(caps.vendor(), caps.model());
            if (caps.roles().contains(ModelRole.EMBEDDINGS) && caps.dimensions() != null
                    && ("stub".equals(caps.vendor()) ? stubProfile : true) && seen.add(key)) {
                views.add(view(new EmbeddingSpace(0, key, caps.vendor(), caps.model(), caps.dimensions(), false),
                        "AVAILABLE", total));
            }
        }
        views.sort(java.util.Comparator.comparingInt((EmbeddingSpaceView v) -> switch (v.status()) {
            case "ACTIVE" -> 0;
            case "BACKFILLING" -> 1;
            case "INACTIVE" -> 2;
            default -> 3;
        }).thenComparing(EmbeddingSpaceView::key));
        return new EmbeddingSpacesOverview(active.map(EmbeddingSpace::key).orElse(null),
                filling.map(EmbeddingSpace::key).orElse(null), views, COST_NOTE, spaces.fellBackFrom().orElse(null),
                problem);
    }

    private static String status(EmbeddingSpace space, int activeId, Optional<EmbeddingSpace> filling) {
        if (space.id() == activeId) {
            return "ACTIVE";
        }
        return filling.isPresent() && filling.get().id() == space.id() ? "BACKFILLING" : "INACTIVE";
    }

    private EmbeddingSpaceView view(EmbeddingSpace space, String status, int totalBooks) {
        String reason = null;
        boolean callable = true;
        try {
            EmbeddingGateway.ModelInfo info = gateway.resolve(space.vendor(), space.model());
            if (space.dimensions() > EmbeddingSpaces.MAX_DIMENSIONS) {
                callable = false;
                reason = EmbeddingSpaces.tooLarge(space.key(), space.dimensions());
            } else if (info.substituted()) {
                callable = false;
                reason = "No API key for " + space.vendor() + "; " + info.vendor() + "/" + info.model()
                        + " would answer";
            }
        } catch (ModelException e) {
            callable = false;
            reason = e.getMessage();
        }
        int ready = space.id() == 0 ? 0 : jdbc.queryForObject("""
                SELECT count(*)::int FROM book_embedding_state b JOIN chunk_set cs ON cs.book_id = b.book_id
                WHERE b.space_id = ? AND b.ready_at IS NOT NULL AND cs.chunk_count > 0""", Integer.class, space.id());
        Instant activatedAt = space.id() == 0 ? null : jdbc.query(
                "SELECT activated_at FROM embedding_space WHERE id = ?", rs -> {
                    if (!rs.next()) {
                        return null;
                    }
                    Timestamp at = rs.getTimestamp(1);
                    return at == null ? null : at.toInstant();
                }, space.id());
        EmbeddingBackfillView backfill = "BACKFILLING".equals(status) ? backfill(space, totalBooks, ready) : null;
        boolean holds = "INACTIVE".equals(status) && spaces.holdsVectors(space);
        return new EmbeddingSpaceView(space.key(), space.vendor(), space.model(), space.dimensions(), status, callable, reason,
                ready, totalBooks, activatedAt, backfill, holds);
    }

    private EmbeddingBackfillView backfill(EmbeddingSpace space, int totalBooks, int ready) {
        var row = jdbc.queryForMap("SELECT backfill_started_at, backfill_problem FROM embedding_space WHERE id = ?",
                space.id());
        Timestamp started = (Timestamp) row.get("backfill_started_at");
        Instant startedAt = started == null ? null : started.toInstant();
        String notReadyFailed = """
                FROM processing_job j JOIN chunk_set cs ON cs.book_id = j.book_id
                WHERE j.stage = 'EMBED' AND j.status IN ('FAILED', 'BLOCKED') AND cs.chunk_count > 0
                  AND NOT EXISTS (SELECT 1 FROM book_embedding_state b WHERE b.book_id = j.book_id
                                  AND b.space_id = ? AND b.ready_at IS NOT NULL)""";
        int failed = jdbc.queryForObject("SELECT count(*)::int " + notReadyFailed, Integer.class, space.id());
        List<UUID> failedIds = jdbc.queryForList("SELECT j.book_id " + notReadyFailed + " ORDER BY j.updated_at LIMIT 20",
                UUID.class, space.id());
        // counters come from the per-book state and the chunk sets, not from the chunk tables
        long chunksTotal = jdbc.queryForObject("SELECT coalesce(sum(chunk_count), 0) FROM chunk_set", Long.class);
        long chunksEmbedded = jdbc.queryForObject(
                "SELECT coalesce(sum(embedded_chunks), 0) FROM book_embedding_state WHERE space_id = ?", Long.class,
                space.id());
        long toEmbed = jdbc.queryForObject("""
                SELECT coalesce(sum(cs.token_count * (1 - least(coalesce(b.embedded_chunks, 0)::float8
                                                                 / cs.chunk_count, 1))), 0)::bigint
                FROM chunk_set cs LEFT JOIN book_embedding_state b ON b.book_id = cs.book_id AND b.space_id = ?
                WHERE cs.chunk_count > 0""", Long.class, space.id());
        long spent = jdbc.queryForObject("""
                SELECT coalesce(sum(input_tokens), 0) FROM llm_call WHERE role = 'embeddings' AND vendor = ?
                  AND model = ? AND status = 'SUCCEEDED' AND (?::timestamptz IS NULL OR started_at >= ?::timestamptz)""",
                Long.class, space.vendor(), space.model(), started, started);
        List<EmbeddingBackfillPart> partViews = new ArrayList<>();
        for (SpaceBackfill part : parts.orderedStream().toList()) {
            SpaceBackfill.Progress progress = part.progress(space);
            partViews.add(new EmbeddingBackfillPart(part.name(), progress.done(), progress.total()));
        }
        return new EmbeddingBackfillView(startedAt, totalBooks, ready, failed, failedIds, chunksTotal, chunksEmbedded,
                toEmbed, spent, partViews, (String) row.get("backfill_problem"));
    }
}
