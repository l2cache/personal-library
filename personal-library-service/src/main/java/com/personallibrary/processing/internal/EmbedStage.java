package com.personallibrary.processing.internal;

import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import com.personallibrary.model.BatchGateway;
import com.personallibrary.model.CallContext;
import com.personallibrary.model.EmbeddingGateway;
import com.personallibrary.processing.EmbeddingSpace;
import com.personallibrary.processing.EmbeddingSpaces;
import com.personallibrary.processing.Stage;
import com.personallibrary.processing.StageContext;
import com.personallibrary.processing.StageFatalException;
import com.personallibrary.processing.StageWaitingException;
import com.personallibrary.processing.StageKey;
import com.personallibrary.processing.StageOutcome;
import com.personallibrary.shared.BookId;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.BatchPreparedStatementSetter;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * {@code EMBED}: embeds the chunks of a book that have no vector in the active embedding space, in three separate
 * steps so that the vectors can come from another route (a vendor batch) without touching the others:
 * <ol>
 *   <li><b>plan</b> - which chunks lack a vector and how they are grouped into requests ({@link EmbeddingPlanner});</li>
 *   <li><b>obtain</b> - the vectors of one request ({@link VectorProvider}; here {@link SyncVectorProvider});</li>
 *   <li><b>store</b> - the vectors of one request in one short transaction ({@link #store}); the progress counters of
 *       the book follow in the same transaction.</li>
 * </ol>
 * A chunk that already has a vector in the space is never sent again, so running the stage on a book whose text did not
 * change costs no request. The book is ready for questions in the space when the last vector is stored (the stage's
 * final transaction states it); a stage that ends with a chunk still lacking its vector fails instead of finishing.
 *
 * <p>The stage is also {@linkplain #outdated outdated} when the active space changed to one the book has no vectors in:
 * that is the "additional indexing" of a book for a second embedding vendor.
 */
@Component
class EmbedStage implements Stage {

    private final EmbeddingSpaces spaces;
    private final EmbeddingGateway gateway;
    private final VectorProvider provider;
    private final EmbeddingStates states;
    private final IndexingProperties properties;
    private final JdbcTemplate jdbc;
    private final ObjectProvider<StageRegistry> registry;

    EmbedStage(EmbeddingSpaces spaces, EmbeddingGateway gateway, VectorProvider provider, EmbeddingStates states,
            IndexingProperties properties, JdbcTemplate jdbc,
            ObjectProvider<StageRegistry> registry) {
        this.spaces = spaces;
        this.gateway = gateway;
        this.provider = provider;
        this.states = states;
        this.properties = properties;
        this.jdbc = jdbc;
        this.registry = registry;
    }

    @Override
    public StageKey key() {
        return StageKey.EMBED;
    }

    @Override
    public Set<StageKey> after() {
        return Set.of(StageKey.CHUNK);
    }

    /**
     * Whether the stages behind EMBED must run again: this run (claimed at the job's {@code started_at}) stored vectors
     * in the active space and a stage behind EMBED has finished, so it may have read without them (it can even have
     * finished after this run began without seeing vectors stored meanwhile). A run that stored nothing in the active
     * space only filled another one and ends {@linkplain StageOutcome#supplementary supplementary}. Derived from
     * stored rows, so a rolled back completion or a restart cannot lose it.
     */
    private boolean dependentsReadLess(JdbcTemplate t, BookId bookId, EmbeddingSpace active) {
        String[] dependents = registry.getObject().softDependents(StageKey.EMBED).stream().map(StageKey::value)
                .toArray(String[]::new);
        return Boolean.TRUE.equals(t.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM chunk_embedding e, processing_job me
                               WHERE e.book_id = ? AND e.space_id = ? AND me.book_id = e.book_id
                                 AND me.stage = 'EMBED' AND e.created_at >= me.started_at)
                       AND EXISTS (SELECT 1 FROM processing_job j
                                   WHERE j.book_id = ? AND j.stage = ANY (?) AND j.status IN ('DONE', 'SKIPPED'))""",
                Boolean.class, bookId.value(), active.id(), bookId.value(), dependents));
    }

    /** An embedding space that lacks vectors is something to fill, not a change of what the stages behind read. */
    @Override
    public boolean outdatedInvalidatesDependents() {
        return false;
    }

    /** Also run again when the chunks are rebuilt; what is already embedded costs nothing. */
    @Override
    public Set<StageKey> softAfter() {
        return Set.of(StageKey.CHUNK);
    }

    @Override
    public boolean requiresTextLayer() {
        return true;
    }

    @Override
    public boolean outdated(BookId bookId) {
        return targets().stream().anyMatch(space -> missing(jdbc, bookId, space) > 0);
    }

    /**
     * The spaces a book is embedded in: the active one first (the book can be asked about as soon as it is there) and,
     * while the owner switches, the one being filled.
     */
    private List<EmbeddingSpace> targets() {
        List<EmbeddingSpace> targets = new ArrayList<>();
        targets.add(spaces.active());
        spaces.backfilling().ifPresent(targets::add);
        return targets;
    }

    /** Step 1: the chunks without a vector in the space, grouped into requests. */
    private List<List<EmbeddingPlanner.ChunkRef>> plan(BookId bookId, EmbeddingSpace space) {
        EmbeddingGateway.Limits limits = gateway.limits(space.vendor(), space.model());
        List<EmbeddingPlanner.ChunkRef> missing = jdbc.query("""
                SELECT c.id, c.token_count FROM chunk c
                WHERE c.book_id = ? AND NOT EXISTS (SELECT 1 FROM chunk_embedding e
                                                    WHERE e.chunk_id = c.id AND e.space_id = ?)
                ORDER BY c.ordinal""", (rs, n) -> new EmbeddingPlanner.ChunkRef(rs.getObject(1, UUID.class), rs.getInt(2)),
                bookId.value(), space.id());
        return EmbeddingPlanner.plan(missing, limits, properties);
    }

    /** Batch mode: the same plan, each request of it one request of a vendor batch. */
    @Override
    public boolean supportsBatch() {
        return true;
    }

    @Override
    public List<BatchGateway.Work> toBatchRequests(StageContext context) {
        BookId bookId = context.bookId();
        List<BatchGateway.Work> work = new ArrayList<>();
        for (EmbeddingSpace space : targets()) {
            for (List<EmbeddingPlanner.ChunkRef> batch : plan(bookId, space)) {
                List<VectorProvider.Item> items = load(batch);
                if (items.isEmpty()) {
                    continue;
                }
                // the key names the space too: the same chunk is asked for in two spaces during a switch
                work.add(new BatchGateway.EmbeddingWork("embed:" + space.id() + ":" + items.get(0).chunkId(),
                        space.vendor(), space.model(), items.stream().map(i -> i.text().strip()).toList(),
                        items.stream().map(i -> "chunk:" + i.chunkId()).toList(),
                        CallContext.of(SyncVectorProvider.PURPOSE).forBook(bookId.value())));
            }
        }
        return work;
    }

    /** Step 3 for the vectors a vendor batch returned: stored exactly as online vectors are, once per chunk. */
    @Override
    public void applyBatchResults(StageContext context, List<BatchGateway.Item> items) {
        BookId bookId = context.bookId();
        for (BatchGateway.Item item : items) {
            context.checkActive();
            if (item.status() != BatchGateway.ItemStatus.SUCCEEDED || item.embedding() == null) {
                continue; // asked again by the next round
            }
            EmbeddingSpace space = spaces.find(item.vendor() + "/" + item.model()).orElse(null);
            if (space == null || item.embedding().dimensions() != space.dimensions()
                    || item.embedding().vectors().size() != item.references().size()) {
                continue;
            }
            List<VectorProvider.Item> chunks = item.references().stream()
                    .map(r -> new VectorProvider.Item(UUID.fromString(r.substring("chunk:".length())), ""))
                    .toList();
            context.fenced(t -> store(t, bookId, space, chunks, item.embedding().vectors()));
        }
    }

    @Override
    public StageOutcome runOnline(StageContext context) {
        BookId bookId = context.bookId();
        List<EmbeddingSpace> targets = targets();
        EmbeddingSpace active = targets.get(0);

        int requests = 0;
        long tokens = 0;
        int embedded = 0;
        for (EmbeddingSpace space : targets) {
            for (List<EmbeddingPlanner.ChunkRef> batch : plan(bookId, space)) {
                context.checkActive();
                List<VectorProvider.Item> items = load(batch);
                VectorProvider.Vectors vectors = obtain(context, space, items);
                context.checkActive();
                int stored = context.fenced(t -> store(t, bookId, space, items, vectors.vectors()));
                requests++;
                tokens += vectors.tokens();
                embedded += stored;
            }
        }
        int total = jdbc.queryForObject("SELECT count(*)::int FROM chunk WHERE book_id = ?", Integer.class,
                bookId.value());
        int finalRequests = requests;
        long finalTokens = tokens;
        int finalEmbedded = embedded;
        return context.complete(t -> {
            states.refresh(t, bookId);
            for (EmbeddingSpace space : targets) {
                long lacking = missing(t, bookId, space);
                if (lacking > 0) {
                    throw new IllegalStateException(lacking + " of " + total + " chunks still have no vector in "
                            + space.key());
                }
            }
            // vectors made only for the space being filled change nothing the stages behind read
            boolean supplementary = !dependentsReadLess(t, bookId, active);
            String where = targets.stream().map(sp -> sp.key() + " (" + sp.dimensions() + " dimensions)")
                    .collect(java.util.stream.Collectors.joining(" and "));
            if (total == 0) {
                return outcome(supplementary, "No chunks to embed");
            }
            if (finalRequests == 0) {
                var batched = t.queryForMap("""
                        SELECT count(*) AS requests, coalesce(sum(input_tokens), 0) AS tokens FROM llm_call
                        WHERE book_id = ? AND purpose = ? AND mode = 'BATCH' AND status = 'SUCCEEDED'""",
                        bookId.value(), SyncVectorProvider.PURPOSE);
                long batchRequests = ((Number) batched.get("requests")).longValue();
                if (batchRequests > 0) {
                    return outcome(supplementary, String.format(Locale.ROOT, "All %,d chunks embedded in %s through the "
                            + "vendor's batch API: %d request%s, %,d tokens", total, where, batchRequests,
                            batchRequests == 1 ? "" : "s", ((Number) batched.get("tokens")).longValue()));
                }
                return outcome(supplementary, String.format(Locale.ROOT, "All %,d chunks are already embedded in %s; "
                        + "no embedding request", total, where));
            }
            return outcome(supplementary, String.format(Locale.ROOT, "%,d chunk vectors embedded in %s: %d request%s, "
                    + "%,d tokens (%,d chunks)", finalEmbedded, where, finalRequests, finalRequests == 1 ? "" : "s",
                    finalTokens, total));
        });
    }

    /**
     * Asks the provider for the vectors and sorts a vendor failure into the three things it can mean: the key or the
     * model is wrong (fails at once, the owner must act), the service is down or limiting (the stage waits and tries
     * again over hours, without failing the book), or anything else (an ordinary failed attempt).
     */
    private VectorProvider.Vectors obtain(StageContext context, EmbeddingSpace space, List<VectorProvider.Item> items) {
        try {
            return provider.obtain(context, space, items);
        } catch (com.personallibrary.model.ModelException e) {
            String vendor = space.vendor();
            switch (e.code()) {
                case "VENDOR_AUTH_FAILED" -> throw new StageFatalException("The embedding service " + vendor
                        + " rejected the API key. Fix the key (PL_" + vendor.toUpperCase(java.util.Locale.ROOT)
                        + "_API_KEY) and press Retry.", e);
                case "MODEL_NOT_IN_CATALOG", "MODEL_VENDOR_UNKNOWN", "MODEL_ROLE_UNSUPPORTED" ->
                        throw new StageFatalException("The embedding model " + space.key()
                                + " cannot be used: " + e.getMessage(), e);
                case "VENDOR_RATE_LIMITED", "MODEL_VENDOR_UNAVAILABLE", "MODEL_CALL_FAILED", "MODEL_CALL_TIMEOUT" ->
                        throw new StageWaitingException("the embedding service " + vendor + " is not answering ("
                                + e.getMessage() + ")", e);
                default -> throw e;
            }
        }
    }

    private static StageOutcome outcome(boolean supplementary, String summary) {
        return supplementary ? StageOutcome.supplementary(summary) : StageOutcome.done(summary);
    }

    private static long missing(JdbcTemplate t, BookId bookId, EmbeddingSpace space) {
        return t.queryForObject("""
                SELECT count(*) FROM chunk c WHERE c.book_id = ? AND NOT EXISTS (
                    SELECT 1 FROM chunk_embedding e WHERE e.chunk_id = c.id AND e.space_id = ?)""", Long.class,
                bookId.value(), space.id());
    }

    private List<VectorProvider.Item> load(List<EmbeddingPlanner.ChunkRef> batch) {
        UUID[] ids = batch.stream().map(EmbeddingPlanner.ChunkRef::id).toArray(UUID[]::new);
        Map<UUID, String> texts = jdbc.query("SELECT id, text FROM chunk WHERE id = ANY (?)",
                ps -> ps.setArray(1, ps.getConnection().createArrayOf("uuid", ids)),
                rs -> {
                    Map<UUID, String> found = new java.util.HashMap<>();
                    while (rs.next()) {
                        found.put(rs.getObject(1, UUID.class), rs.getString(2));
                    }
                    return found;
                });
        List<VectorProvider.Item> items = new ArrayList<>();
        for (UUID id : ids) {
            String text = texts.get(id);
            if (text != null) { // a chunk that was replaced meanwhile is simply not embedded
                items.add(new VectorProvider.Item(id, text));
            }
        }
        return items;
    }

    /**
     * Stores one request's vectors (a chunk that no longer exists or already has its vector is skipped) and updates
     * the book's counters in the same transaction. Returns how many were stored.
     */
    private int store(JdbcTemplate t, BookId bookId, EmbeddingSpace space, List<VectorProvider.Item> items,
            List<float[]> vectors) {
        // A space that is neither ACTIVE nor BACKFILLING (a switch was just cancelled, its vectors are being deleted)
        // gets nothing: the share lock on its row also makes a deletion wait for this transaction.
        String status = t.queryForObject("SELECT status FROM embedding_space WHERE id = ? FOR SHARE", String.class,
                space.id());
        if (!"ACTIVE".equals(status) && !"BACKFILLING".equals(status)) {
            return 0;
        }
        int[] counts = t.batchUpdate("""
                INSERT INTO chunk_embedding (chunk_id, space_id, book_id, embedding)
                SELECT c.id, ?, c.book_id, CAST(? AS vector) FROM chunk c WHERE c.id = ?
                ON CONFLICT (chunk_id, space_id) DO NOTHING""", new BatchPreparedStatementSetter() {
            @Override
            public void setValues(PreparedStatement ps, int i) throws SQLException {
                ps.setInt(1, space.id());
                ps.setString(2, literal(vectors.get(i)));
                ps.setObject(3, items.get(i).chunkId());
            }

            @Override
            public int getBatchSize() {
                return items.size();
            }
        });
        states.refresh(t, bookId);
        int stored = 0;
        for (int c : counts) {
            stored += Math.max(c, 0) > 0 || c == java.sql.Statement.SUCCESS_NO_INFO ? 1 : 0;
        }
        return stored;
    }

    /** The text form pgvector reads: {@code [0.1,0.2,...]}. */
    static String literal(float[] vector) {
        StringBuilder text = new StringBuilder(vector.length * 10 + 2).append('[');
        for (int i = 0; i < vector.length; i++) {
            if (i > 0) {
                text.append(',');
            }
            text.append(vector[i]);
        }
        return text.append(']').toString();
    }
}
