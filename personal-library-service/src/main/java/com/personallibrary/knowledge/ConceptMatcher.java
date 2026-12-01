package com.personallibrary.knowledge;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.personallibrary.knowledge.internal.Concepts;
import com.personallibrary.model.CallContext;
import com.personallibrary.model.EmbeddingGateway;
import com.personallibrary.model.ModelException;
import com.personallibrary.processing.EmbeddingSpace;
import com.personallibrary.processing.EmbeddingSpaces;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * Finds the concepts of the library that a piece of text (a subject, a question, a topic) is about: concepts whose name
 * or alias occurs in the text as words, and concepts whose vector in the active embedding space is near the vector of
 * the text. Only concepts that some book speaks of are found.
 */
@Service
public class ConceptMatcher {

    private static final Logger log = LoggerFactory.getLogger(ConceptMatcher.class);

    /** Cosine similarity a concept needs to count as near the text. */
    public static final double MIN_SIMILARITY = 0.5;

    /** How a concept was found: its name or an alias is in the text, or its vector is near the text's. */
    public enum How { NAME, ALIAS, SIMILAR }

    public record Match(UUID id, String name, String description, How how, double similarity) {
    }

    /**
     * @param vectorProblem why the nearness search could not run (the text could not be embedded); null when it ran. The
     *                      matches are then those of the names alone.
     */
    public record Matches(List<Match> matches, String vectorProblem) {
    }

    private final JdbcClient jdbc;
    private final EmbeddingGateway embeddings;
    private final EmbeddingSpaces spaces;

    ConceptMatcher(JdbcClient jdbc, EmbeddingGateway embeddings, EmbeddingSpaces spaces) {
        this.jdbc = jdbc;
        this.embeddings = embeddings;
        this.spaces = spaces;
    }

    /** At most {@code limit} matches: those found by name first (longest name first), then the nearest. */
    public Matches match(String text, int limit, CallContext context) {
        String norm = Concepts.normalize(text);
        Map<UUID, Match> found = new LinkedHashMap<>();
        if (!norm.isEmpty()) {
            String padded = " " + norm + " ";
            jdbc.sql("""
                    SELECT * FROM (SELECT c.id, c.name, c.description, 'NAME' AS how FROM concept c
                    WHERE position(' ' || c.normalized_name || ' ' IN :text) > 0
                      AND EXISTS (SELECT 1 FROM concept_mention m WHERE m.concept_id = c.id)
                    UNION ALL
                    SELECT c.id, c.name, c.description, 'ALIAS' FROM concept c JOIN concept_alias a ON a.concept_id = c.id
                    WHERE position(' ' || a.normalized_alias || ' ' IN :text) > 0
                      AND EXISTS (SELECT 1 FROM concept_mention m WHERE m.concept_id = c.id)
                    ) found ORDER BY length(name) DESC, name LIMIT :limit""").param("text", padded).param("limit", limit)
                    .query((rs, n) -> new Match(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
                            How.valueOf(rs.getString(4)), 1.0)).list().forEach(m -> found.putIfAbsent(m.id(), m));
        }
        String problem = null;
        if (found.size() < limit && !text.isBlank()) {
            try {
                for (Match m : nearest(text, limit, context)) {
                    if (found.size() < limit) {
                        found.putIfAbsent(m.id(), m);
                    }
                }
            } catch (ModelException | IllegalStateException e) {
                problem = e.getMessage();
                log.warn("The concepts near \"{}\" could not be searched: {}", text, e.getMessage());
            }
        }
        return new Matches(new ArrayList<>(found.values()), problem);
    }

    private List<Match> nearest(String text, int limit, CallContext context) {
        EmbeddingSpace space = spaces.active();
        EmbeddingGateway.Result vectors = embeddings.embed(EmbeddingGateway.Call.of(List.of(text),
                EmbeddingGateway.Purpose.QUERY, context));
        if (vectors.dimensions() != space.dimensions() || vectors.vectors().size() != 1) {
            throw new IllegalStateException("The text was not embedded in the active embedding space");
        }
        String d = Integer.toString(space.dimensions());
        return jdbc.sql("SELECT c.id, c.name, c.description, 1 - (ce.embedding::vector(" + d + ") <=> CAST(:q AS vector(" + d
                + "))) AS cos FROM concept_embedding ce JOIN concept c ON c.id = ce.concept_id WHERE ce.space_id = :space"
                + " AND EXISTS (SELECT 1 FROM concept_mention m WHERE m.concept_id = c.id) ORDER BY ce.embedding::vector("
                + d + ") <=> CAST(:q AS vector(" + d + ")), c.id LIMIT :limit")
                .param("q", Concepts.literal(vectors.vectors().get(0))).param("space", space.id())
                .param("limit", limit).query((rs, n) -> new Match(rs.getObject(1, UUID.class), rs.getString(2),
                        rs.getString(3), How.SIMILAR, rs.getDouble(4))).list().stream()
                .filter(m -> m.similarity() >= MIN_SIMILARITY).toList();
    }
}
