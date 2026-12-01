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
        Optional<EmbeddingSpace> current = jdbc.sql(SELECT + " WHERE status = 'ACTIVE'")
                .query((rs, n) -> row(rs)).optional();
        if (current.isPresent() && servable(current.get())) {
            return current.get();
        }
        EmbeddingGateway.ModelInfo model = embeddings.defaultModel();
        String key = EmbeddingSpace.keyOf(model.vendor(), model.model());
        // serialise registrations of concurrent workers
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtext('embedding_space'))").query((rs, n) -> 0).single();
        Optional<EmbeddingSpace> target = find(key);
        if (target.isPresent() && target.get().dimensions() != model.dimensions()) {
            throw new IllegalStateException("The embedding space " + key + " has " + target.get().dimensions()
                    + " dimensions but the configuration says " + model.dimensions()
                    + "; give the model with another size a name of its own");
        }
        if (target.isPresent() && target.get().active()) {
            return target.get();
        }
        jdbc.sql("UPDATE embedding_space SET status = 'INACTIVE' WHERE status = 'ACTIVE'").update();
        if (target.isEmpty()) {
            int id = jdbc.sql("""
                    INSERT INTO embedding_space (key, vendor, model, dimensions, status, activated_at)
                    VALUES (:key, :vendor, :model, :dimensions, 'ACTIVE', now()) RETURNING id""")
                    .param("key", key).param("vendor", model.vendor()).param("model", model.model())
                    .param("dimensions", model.dimensions()).query(Integer.class).single();
            createIndex(id, model.dimensions());
            log.info("Registered embedding space {} ({} dimensions) and made it active", key, model.dimensions());
        } else {
            jdbc.sql("UPDATE embedding_space SET status = 'ACTIVE', activated_at = now(), backfill_started_at = NULL,"
                    + " backfill_problem = NULL WHERE key = :key").param("key", key).update();
            log.info("Embedding space {} is active", key);
        }
        return find(key).orElseThrow();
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
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtext('embedding_space'))").query((rs, n) -> 0).single();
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
    public void startBackfill(EmbeddingSpace space) {
        jdbc.sql("UPDATE embedding_space SET status = 'BACKFILLING', backfill_started_at = now(),"
                + " backfill_problem = NULL WHERE id = :id AND status = 'INACTIVE'").param("id", space.id()).update();
    }

    /** Ends a backfill without a swap: the space keeps what it holds. Used by the switch. */
    public void cancelBackfill() {
        jdbc.sql("UPDATE embedding_space SET status = 'INACTIVE', backfill_problem = NULL"
                + " WHERE status = 'BACKFILLING'").update();
    }

    /** The BACKFILLING space becomes the active one, the active one inactive. Used by the switch. */
    @Transactional
    public void promote(EmbeddingSpace space) {
        jdbc.sql("UPDATE embedding_space SET status = 'INACTIVE' WHERE status = 'ACTIVE'").update();
        jdbc.sql("UPDATE embedding_space SET status = 'ACTIVE', activated_at = now(), backfill_problem = NULL"
                + " WHERE id = :id").param("id", space.id()).update();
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
     * The SQL expression of the vector column in the space's own size, the one its HNSW index is built on:
     * {@code (embedding::vector(1024))}. Distances computed on it can use the index.
     */
    public static String vectorExpression(EmbeddingSpace space) {
        return "(ce.embedding::vector(" + space.dimensions() + "))";
    }

    private void createIndex(int id, int dimensions) {
        jdbc.sql("CREATE INDEX IF NOT EXISTS chunk_embedding_hnsw_" + id + " ON chunk_embedding USING hnsw ("
                + "(embedding::vector(" + dimensions + ")) vector_cosine_ops) WHERE space_id = " + id).update();
    }

    private static EmbeddingSpace row(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new EmbeddingSpace(rs.getInt("id"), rs.getString("key"), rs.getString("vendor"),
                rs.getString("model"), rs.getInt("dimensions"), "ACTIVE".equals(rs.getString("status")));
    }
}
