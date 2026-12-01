package com.personallibrary.knowledge.internal;

import java.util.List;
import java.util.UUID;

import com.personallibrary.model.CallContext;
import com.personallibrary.model.EmbeddingGateway;
import com.personallibrary.processing.EmbeddingSpace;
import com.personallibrary.processing.SpaceBackfill;
import com.personallibrary.processing.StageMemo;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * The vectors of "name - description" of every concept in the space the owner is switching to, so that concept linking
 * (its shortlist of nearest concepts) works on the new space from the moment it is active. A concept created while
 * the switch runs is embedded in the active space only; the linking stage tops up what the space then lacks.
 */
@Component
class ConceptBackfill implements SpaceBackfill {

    /** Concepts embedded per call of {@link #advance}: one request. */
    private static final int BATCH = 64;

    private final JdbcClient jdbc;
    private final EmbeddingGateway embeddings;

    ConceptBackfill(JdbcClient jdbc, EmbeddingGateway embeddings) {
        this.jdbc = jdbc;
        this.embeddings = embeddings;
    }

    @Override
    public String name() {
        return "concepts";
    }

    private record Row(UUID id, String name, String description, String hash) {
        boolean current() {
            return hash != null && hash.equals(StageMemo.hash(Concepts.vectorText(name, description)));
        }
    }

    /** Every concept with the hash of the text its vector in the space was made from (null: no vector there). */
    private List<Row> rows(EmbeddingSpace target) {
        return jdbc.sql("""
                SELECT c.id, c.name, c.description, e.text_hash FROM concept c
                LEFT JOIN concept_embedding e ON e.concept_id = c.id AND e.space_id = :space
                ORDER BY c.created_at, c.id""").param("space", target.id())
                .query((rs, n) -> new Row(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
                        rs.getString(4))).list();
    }

    @Override
    public Progress progress(EmbeddingSpace target) {
        List<Row> rows = rows(target);
        return new Progress(rows.stream().filter(Row::current).count(), rows.size());
    }

    @Override
    public Progress advance(EmbeddingSpace target) {
        // a concept whose name or description changed after its vector was made is embedded again
        List<Row> missing = rows(target).stream().filter(r -> !r.current()).limit(BATCH).toList();
        if (!missing.isEmpty()) {
            List<String> texts = missing.stream().map(m -> Concepts.vectorText(m.name(), m.description())).toList();
            EmbeddingGateway.Result vectors = embeddings.embed(new EmbeddingGateway.Call(target.vendor(),
                    target.model(), texts, EmbeddingGateway.Purpose.DOCUMENT, CallContext.of("BACKFILL_CONCEPT_VECTORS")));
            if (vectors.dimensions() != target.dimensions() || vectors.vectors().size() != missing.size()) {
                throw new IllegalStateException("The concept vectors are not in " + target.key() + " ("
                        + vectors.dimensions() + " dimensions, " + target.dimensions() + " expected)");
            }
            for (int i = 0; i < missing.size(); i++) {
                jdbc.sql("""
                        INSERT INTO concept_embedding (concept_id, space_id, text_hash, embedding)
                        VALUES (:concept, :space, :hash, CAST(:vector AS vector))
                        ON CONFLICT (concept_id, space_id) DO UPDATE SET text_hash = EXCLUDED.text_hash,
                            embedding = EXCLUDED.embedding, created_at = now()""")
                        .param("concept", missing.get(i).id()).param("space", target.id())
                        .param("hash", StageMemo.hash(texts.get(i)))
                        .param("vector", Concepts.literal(vectors.vectors().get(i))).update();
            }
        }
        return progress(target);
    }
}
