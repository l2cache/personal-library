package com.personallibrary.processing;

import java.util.List;
import java.util.Optional;

import com.personallibrary.model.EmbeddingGateway;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The embedding spaces of this installation. A space is registered the first time it is needed; registering creates
 * its partial HNSW index, {@code chunk_embedding_hnsw_<id>}, on the column cast to the space's size, restricted to the
 * space's rows. The spaces keep their vectors when another becomes active, so switching back costs nothing.
 *
 * <p>Exactly one space is ACTIVE (questions are answered from it, new text is embedded in it); at most one is
 * BACKFILLING (the owner asked to switch to it, see {@code EmbeddingSwitch}); the others are INACTIVE.
 *
 * <p>The index is created here and not by Flyway because spaces are configuration, not schema. A query against a
 * space MUST use the same expression and the space id (see {@link #vectorExpression}); the id is written into the
 * statement as a literal because a generic plan cannot match a parameter against a partial index.
 */
@Service
public class EmbeddingSpaces {

    private static final Logger log = LoggerFactory.getLogger(EmbeddingSpaces.class);

    /** The most dimensions pgvector's HNSW index takes on {@code vector}; larger spaces are indexed as {@code halfvec}. */
    public static final int VECTOR_INDEX_MAX = 2000;
    /** The most dimensions pgvector's HNSW index takes on {@code halfvec}; no space can be larger. */
    public static final int MAX_DIMENSIONS = 4000;

    private static final String SELECT = "SELECT id, key, vendor, model, dimensions, status FROM embedding_space";

    private final JdbcClient jdbc;
    private final EmbeddingGateway embeddings;

    EmbeddingSpaces(JdbcClient jdbc, EmbeddingGateway embeddings) {
        this.jdbc = jdbc;
        this.embeddings = embeddings;
    }

    /**
     * The active space. It stays what it is until the owner switches (backfill, then swap) as long as its model can be
     * called as itself. When there is no active space yet (a new installation) or the active space's model cannot be
     * called (its vendor has no key and a substitute of another size would answer), the configured embedding model,
     * after substitution, is registered and made active at once: vectors are filed under the model that made them,
     * and the books are embedded there by their next {@code EMBED}; the vectors of the other space stay in it.
     *
     * @throws com.personallibrary.model.ModelException when no embedding model can be resolved
     */
    @Transactional
    public EmbeddingSpace active() {
        Optional<EmbeddingSpace> current = current();
        if (current.isPresent() && servable(current.get())) {
            return current.get();
        }
        EmbeddingGateway.ModelInfo model;
        try {
            model = embeddings.defaultModel();
        } catch (com.personallibrary.model.ModelException e) {
            if (current.isPresent()) {
                log.warn("The active embedding space {} cannot be called and no other embedding model can be resolved"
                        + " ({}); it stays the active space", current.get().key(), e.getMessage());
                return current.get();
            }
            throw e;
        }
        String key = EmbeddingSpace.keyOf(model.vendor(), model.model());
        // serialise registrations and swaps; look again under the lock, a switch may have finished meanwhile
        lock();
        current = current();
        if (current.isPresent() && servable(current.get())) {
            return current.get();
        }
        Optional<EmbeddingSpace> target = find(key);
        if (target.isPresent() && target.get().dimensions() != model.dimensions()) {
            throw new IllegalStateException("The embedding space " + key + " has " + target.get().dimensions()
                    + " dimensions but the configuration says " + model.dimensions()
                    + "; give the model with another size a name of its own");
        }
        if (target.isPresent() && target.get().active()) {
            return target.get();
        }
        String fellBackFrom = current.map(EmbeddingSpace::key).orElse(null);
        jdbc.sql("UPDATE embedding_space SET status = 'INACTIVE' WHERE status = 'ACTIVE'").update();
        if (target.isEmpty()) {
            int id = jdbc.sql("""
                    INSERT INTO embedding_space (key, vendor, model, dimensions, status, activated_at, fell_back_from)
                    VALUES (:key, :vendor, :model, :dimensions, 'ACTIVE', now(), :from) RETURNING id""")
                    .param("key", key).param("vendor", model.vendor()).param("model", model.model())
                    .param("dimensions", model.dimensions()).param("from", fellBackFrom).query(Integer.class).single();
            createIndex(id, model.dimensions());
            log.info("Registered embedding space {} ({} dimensions) and made it active", key, model.dimensions());
        } else {
            jdbc.sql("UPDATE embedding_space SET status = 'ACTIVE', activated_at = now(), backfill_started_at = NULL,"
                    + " backfill_problem = NULL, fell_back_from = :from WHERE key = :key").param("key", key)
                    .param("from", fellBackFrom).update();
        }
        if (fellBackFrom != null) {
            log.warn("EMBEDDING SPACE FALLBACK: {} cannot be called as itself (its API key is missing), so {} is now "
                    + "the active space and the books are embedded there with that vendor's key. Restore the key and "
                    + "switch back in Settings, Embedding spaces.", fellBackFrom, key);
        }
        return find(key).orElseThrow();
    }

    /** The persisted active space, without registering or changing anything; empty on a new installation. */
    public Optional<EmbeddingSpace> current() {
        return jdbc.sql(SELECT + " WHERE status = 'ACTIVE'").query((rs, n) -> row(rs)).optional();
    }

    /**
     * The space the active one replaced because its model could not be called; empty when the active space was chosen
     * by the owner (or is the first one).
     */
    public Optional<String> fellBackFrom() {
        return jdbc.sql("SELECT fell_back_from FROM embedding_space WHERE status = 'ACTIVE' AND fell_back_from IS NOT"
                + " NULL").query(String.class).optional();
    }

    private void lock() {
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtext('embedding_space'))").query((rs, n) -> 0).single();
    }

    /** Whether the space's model is called as itself now: no substitute of another model answers for it. */
    public boolean servable(EmbeddingSpace space) {
        try {
            EmbeddingGateway.ModelInfo info = embeddings.resolve(space.vendor(), space.model());
            return !info.substituted() && info.dimensions() == space.dimensions();
        } catch (com.personallibrary.model.ModelException e) {
            return false;
        }
    }

    /** The space the owner asked to switch to, still being filled; empty when no switch is under way. */
    public Optional<EmbeddingSpace> backfilling() {
        return jdbc.sql(SELECT + " WHERE status = 'BACKFILLING'").query((rs, n) -> row(rs)).optional();
    }

    /**
     * Registers the model's space (creating its index) when it is new and returns it; the status of an existing space
     * is not touched. Used by the switch.
     */
    @Transactional
    public EmbeddingSpace register(EmbeddingGateway.ModelInfo model) {
        String key = EmbeddingSpace.keyOf(model.vendor(), model.model());
        if (model.dimensions() > MAX_DIMENSIONS) {
            throw new com.personallibrary.shared.ApiException(org.springframework.http.HttpStatus.BAD_REQUEST,
                    "EMBEDDING_SPACE_TOO_LARGE", tooLarge(key, model.dimensions()));
        }
        lock();
        Optional<EmbeddingSpace> existing = find(key);
        if (existing.isPresent()) {
            if (existing.get().dimensions() != model.dimensions()) {
                throw new IllegalStateException("The embedding space " + key + " has " + existing.get().dimensions()
                        + " dimensions but the catalog says " + model.dimensions());
            }
            return existing.get();
        }
        int id = jdbc.sql("""
                INSERT INTO embedding_space (key, vendor, model, dimensions, status)
                VALUES (:key, :vendor, :model, :dimensions, 'INACTIVE') RETURNING id""")
                .param("key", key).param("vendor", model.vendor()).param("model", model.model())
                .param("dimensions", model.dimensions()).query(Integer.class).single();
        createIndex(id, model.dimensions());
        log.info("Registered embedding space {} ({} dimensions)", key, model.dimensions());
        return find(key).orElseThrow();
    }

    /** Marks an inactive space as the one being filled. Used by the switch. */
    @Transactional
    public void startBackfill(EmbeddingSpace space) {
        lock();
        int n = jdbc.sql("UPDATE embedding_space SET status = 'BACKFILLING', backfill_started_at = now(),"
                + " backfill_problem = NULL WHERE id = :id AND status = 'INACTIVE'").param("id", space.id()).update();
        if (n != 1) {
            throw new IllegalStateException("The embedding space " + space.key() + " is not inactive");
        }
    }

    /** Ends a backfill without a swap: the space keeps what it holds. Used by the switch. */
    @Transactional
    public void cancelBackfill() {
        lock();
        jdbc.sql("UPDATE embedding_space SET status = 'INACTIVE', backfill_problem = NULL"
                + " WHERE status = 'BACKFILLING'").update();
    }

    /**
     * The BACKFILLING space becomes the active one, the active one inactive. Used by the switch.
     *
     * @throws IllegalStateException when the space is not BACKFILLING any more (the switch was ended or replaced)
     */
    @Transactional
    public void promote(EmbeddingSpace space) {
        lock();
        boolean filling = jdbc.sql("SELECT EXISTS (SELECT 1 FROM embedding_space WHERE id = :id AND status ="
                + " 'BACKFILLING')").param("id", space.id()).query(Boolean.class).single();
        if (!filling) {
            throw new IllegalStateException("The embedding space " + space.key() + " is not being filled any more");
        }
        jdbc.sql("UPDATE embedding_space SET status = 'INACTIVE' WHERE status = 'ACTIVE'").update();
        int n = jdbc.sql("UPDATE embedding_space SET status = 'ACTIVE', activated_at = now(), backfill_problem = NULL,"
                + " fell_back_from = NULL WHERE id = :id AND status = 'BACKFILLING'").param("id", space.id()).update();
        if (n != 1) {
            throw new IllegalStateException("The embedding space " + space.key() + " could not be made active");
        }
    }

    /** Records why the backfill does not advance (null: it does). Used by the switch. */
    public void backfillProblem(EmbeddingSpace space, String problem) {
        jdbc.sql("UPDATE embedding_space SET backfill_problem = :p WHERE id = :id AND status = 'BACKFILLING'")
                .param("p", problem).param("id", space.id()).update();
    }

    public List<EmbeddingSpace> all() {
        return jdbc.sql(SELECT + " ORDER BY id").query((rs, n) -> row(rs)).list();
    }

    public Optional<EmbeddingSpace> find(String key) {
        return jdbc.sql(SELECT + " WHERE key = :key").param("key", key).query((rs, n) -> row(rs)).optional();
    }

    /**
     * The pgvector type the space's distances are computed in and its HNSW index is built on: {@code vector} up to
     * {@link #VECTOR_INDEX_MAX} dimensions, {@code halfvec} (16-bit floats, indexable up to {@link #MAX_DIMENSIONS})
     * above. The stored column is {@code vector} (32-bit) either way; only the index and the compared values are
     * halfvec, so a space that grows past 2000 dimensions needs no other change.
     */
    public static String indexType(int dimensions) {
        return dimensions > VECTOR_INDEX_MAX ? "halfvec" : "vector";
    }

    /** {@code type(d)} for the space, for example {@code vector(1024)} or {@code halfvec(3072)}. */
    public static String sqlType(EmbeddingSpace space) {
        return indexType(space.dimensions()) + "(" + space.dimensions() + ")";
    }

    /**
     * The SQL expression of the vector column in the space's own size, the one its HNSW index is built on:
     * {@code (ce.embedding::vector(1024))}, {@code (ce.embedding::halfvec(3072))} above 2000 dimensions. Distances
     * computed on it can use the index; the query vector must be cast with {@link #sqlType}.
     */
    public static String vectorExpression(EmbeddingSpace space) {
        return "(ce.embedding::" + sqlType(space) + ")";
    }

    /** Why a model of this size cannot be a space. */
    public static String tooLarge(String key, int dimensions) {
        return key + " has " + dimensions + " dimensions; the vector index takes at most " + MAX_DIMENSIONS;
    }

    private void createIndex(int id, int dimensions) {
        String type = indexType(dimensions);
        jdbc.sql("CREATE INDEX IF NOT EXISTS chunk_embedding_hnsw_" + id + " ON chunk_embedding USING hnsw ("
                + "(embedding::" + type + "(" + dimensions + ")) " + type + "_cosine_ops) WHERE space_id = " + id)
                .update();
    }

    private static EmbeddingSpace row(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new EmbeddingSpace(rs.getInt("id"), rs.getString("key"), rs.getString("vendor"),
                rs.getString("model"), rs.getInt("dimensions"), "ACTIVE".equals(rs.getString("status")));
    }
}
