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
 * The embedding spaces of this installation. The active space is the one the configured embedding model resolves to
 * (after substitution: while the Voyage key is absent, the OpenAI alternative's space is active, so vectors are filed
 * under the model that made them). A space is registered the first time it is needed; registering creates its
 * partial HNSW index, {@code chunk_embedding_hnsw_<id>}, on the column cast to the space's size, restricted to the
 * space's rows. The spaces keep their vectors when another becomes active, so switching back costs nothing.
 *
 * <p>The index is created here and not by Flyway because spaces are configuration, not schema. A query against a
 * space MUST use the same expression and the space id (see {@link #vectorExpression}); the id is written into the
 * statement as a literal because a generic plan cannot match a parameter against a partial index.
 */
@Service
public class EmbeddingSpaces {

    private static final Logger log = LoggerFactory.getLogger(EmbeddingSpaces.class);

    private final JdbcClient jdbc;
    private final EmbeddingGateway embeddings;

    EmbeddingSpaces(JdbcClient jdbc, EmbeddingGateway embeddings) {
        this.jdbc = jdbc;
        this.embeddings = embeddings;
    }

    /**
     * The active space, registered and activated first when the configured model resolves to a space that is not
     * (the previously active one becomes inactive).
     *
     * @throws com.personallibrary.model.ModelException when no embedding model can be resolved
     */
    @Transactional
    public EmbeddingSpace active() {
        EmbeddingGateway.ModelInfo model = embeddings.defaultModel();
        String key = EmbeddingSpace.keyOf(model.vendor(), model.model());
        Optional<EmbeddingSpace> current = find(key);
        if (current.isPresent() && current.get().active()) {
            return current.get();
        }
        // serialise registrations of concurrent workers
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtext('embedding_space'))").query((rs, n) -> 0).single();
        current = find(key);
        if (current.isPresent() && current.get().dimensions() != model.dimensions()) {
            throw new IllegalStateException("The embedding space " + key + " has " + current.get().dimensions()
                    + " dimensions but the configuration says " + model.dimensions()
                    + "; give the model with another size a name of its own");
        }
        if (current.isEmpty()) {
            jdbc.sql("UPDATE embedding_space SET status = 'INACTIVE' WHERE status = 'ACTIVE'").update();
            int id = jdbc.sql("""
                    INSERT INTO embedding_space (key, vendor, model, dimensions, status)
                    VALUES (:key, :vendor, :model, :dimensions, 'ACTIVE') RETURNING id""")
                    .param("key", key).param("vendor", model.vendor()).param("model", model.model())
                    .param("dimensions", model.dimensions()).query(Integer.class).single();
            createIndex(id, model.dimensions());
            log.info("Registered embedding space {} ({} dimensions) and made it active", key, model.dimensions());
        } else if (!current.get().active()) {
            jdbc.sql("UPDATE embedding_space SET status = 'INACTIVE' WHERE status = 'ACTIVE'").update();
            jdbc.sql("UPDATE embedding_space SET status = 'ACTIVE' WHERE key = :key").param("key", key).update();
            log.info("Embedding space {} is active again", key);
        }
        return find(key).orElseThrow();
    }

    public List<EmbeddingSpace> all() {
        return jdbc.sql("SELECT id, key, vendor, model, dimensions, status FROM embedding_space ORDER BY id")
                .query((rs, n) -> row(rs)).list();
    }

    public Optional<EmbeddingSpace> find(String key) {
        return jdbc.sql("SELECT id, key, vendor, model, dimensions, status FROM embedding_space WHERE key = :key")
                .param("key", key).query((rs, n) -> row(rs)).optional();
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
