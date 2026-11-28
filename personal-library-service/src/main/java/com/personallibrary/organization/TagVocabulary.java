package com.personallibrary.organization;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * The tag vocabulary as the classification of a book needs it: the existing tags to choose from, the one that a label
 * folds to, and the nearest ones by spelling. Read only; tags are created by {@link BookTagging} and {@link TagService}.
 */
@Service
public class TagVocabulary {

    /** A tag with the number of books that show it (the owner's and the model's). */
    public record VocabularyTag(UUID id, String name, String description, TagSource origin, long bookCount) {
    }

    private final JdbcClient jdbc;

    TagVocabulary(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** The most used tags first (ties by name), at most {@code limit}. */
    public List<VocabularyTag> all(int limit) {
        return jdbc.sql("""
                SELECT t.id, t.name, t.description, t.origin,
                       (SELECT count(*) FROM book_card c WHERE c.tag_ids @> ARRAY[t.id]) AS books
                FROM tag t ORDER BY books DESC, t.normalized_name, t.id LIMIT :limit""").param("limit", limit)
                .query((rs, n) -> row(rs)).list();
    }

    /** How many tags exist. */
    public long count() {
        return jdbc.sql("SELECT count(*) FROM tag").query(Long.class).single();
    }

    public Optional<VocabularyTag> byId(UUID id) {
        return jdbc.sql("""
                SELECT t.id, t.name, t.description, t.origin,
                       (SELECT count(*) FROM book_card c WHERE c.tag_ids @> ARRAY[t.id]) AS books
                FROM tag t WHERE t.id = :id""").param("id", id).query((rs, n) -> row(rs)).optional();
    }

    /** The tag a label is the same as after folding ({@link Tag#normalize}): case, accents and spacing ignored. */
    public Optional<VocabularyTag> exact(String label) {
        return jdbc.sql("""
                SELECT t.id, t.name, t.description, t.origin,
                       (SELECT count(*) FROM book_card c WHERE c.tag_ids @> ARRAY[t.id]) AS books
                FROM tag t WHERE t.normalized_name = :key""").param("key", Tag.normalize(label))
                .query((rs, n) -> row(rs)).optional();
    }

    /**
     * The tags whose folded name is most similar to the label (trigram similarity of at least {@code minSimilarity}, or
     * one name contains the other), the most similar first, at most {@code limit}.
     */
    public List<VocabularyTag> nearest(String label, int limit, double minSimilarity) {
        String key = Tag.normalize(label);
        return jdbc.sql("""
                SELECT t.id, t.name, t.description, t.origin,
                       (SELECT count(*) FROM book_card c WHERE c.tag_ids @> ARRAY[t.id]) AS books
                FROM tag t
                WHERE similarity(t.normalized_name, :key) >= :min
                   OR (length(:key) >= 3 AND position(:key IN t.normalized_name) > 0)
                   OR (length(t.normalized_name) >= 3 AND position(t.normalized_name IN :key) > 0)
                ORDER BY similarity(t.normalized_name, :key) DESC, books DESC, t.normalized_name, t.id
                LIMIT :limit""").param("key", key).param("min", minSimilarity).param("limit", limit)
                .query((rs, n) -> row(rs)).list();
    }

    private static VocabularyTag row(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new VocabularyTag(rs.getObject("id", UUID.class), rs.getString("name"), rs.getString("description"),
                TagSource.valueOf(rs.getString("origin")), rs.getLong("books"));
    }
}
