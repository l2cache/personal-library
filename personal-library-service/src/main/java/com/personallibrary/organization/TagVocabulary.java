package com.personallibrary.organization;

import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The tag vocabulary as the classification of a book needs it: the existing tags to choose from, the one that a label
 * folds to, the nearest ones by spelling, and the labels the owner deleted. Read only; tags are created by
 * {@link BookTagging} and {@link TagService}.
 *
 * <p>A tag the model introduced that no book carries and the owner never touched is not part of the vocabulary here
 * (it is removed when the model stops assigning it, see {@link BookTagging}); this keeps a stray row from showing up in
 * the questions asked about other books.
 */
@Service
public class TagVocabulary {

    /** A tag with the number of books that show it (the owner's and the model's). */
    public record VocabularyTag(UUID id, String name, String description, TagSource origin, long bookCount) {
    }

    /** Hides the tags of the model that no book carries and the owner did not touch. */
    static final String VISIBLE = "(t.origin <> 'MODEL' OR t.owner_touched OR EXISTS"
            + " (SELECT 1 FROM book_card c WHERE c.tag_ids @> ARRAY[t.id]))";

    private final JdbcClient jdbc;
    private final TransactionTemplate transaction;

    TagVocabulary(JdbcClient jdbc, PlatformTransactionManager transactionManager) {
        this.jdbc = jdbc;
        this.transaction = new TransactionTemplate(transactionManager);
    }

    /** The most used tags first (ties by name), at most {@code limit}; one pass over the cards for every count. */
    public List<VocabularyTag> all(int limit) {
        return jdbc.sql("""
                SELECT t.id, t.name, t.description, t.origin, coalesce(u.n, 0) AS books
                FROM tag t LEFT JOIN (SELECT x AS id, count(*) AS n FROM book_card, unnest(tag_ids) AS x GROUP BY x) u
                    ON u.id = t.id
                WHERE %s ORDER BY books DESC, t.normalized_name, t.id LIMIT :limit""".formatted(VISIBLE))
                .param("limit", limit).query((rs, n) -> row(rs)).list();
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
     * The tags whose folded name is similar to the label (trigram similarity of at least {@code minSimilarity}, or the
     * label's name contains it), the most similar first, at most {@code limit}. Uses the trigram index
     * ({@code tag_name_trgm_idx}): the threshold is set for this statement only, and the number of books is counted for
     * the few rows returned, not for every tag.
     */
    public List<VocabularyTag> nearest(String label, int limit, double minSimilarity) {
        String key = Tag.normalize(label);
        String contains = "%" + key.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
        return transaction.execute(status -> {
            jdbc.sql("SELECT set_config('pg_trgm.similarity_threshold', :t, true)")
                    .param("t", Double.toString(minSimilarity)).query(String.class).single();
            return jdbc.sql("SELECT x.id, x.name, x.description, x.origin,"
                    + " (SELECT count(*) FROM book_card c WHERE c.tag_ids @> ARRAY[x.id]) AS books"
                    + " FROM (SELECT t.id, t.name, t.description, t.origin, t.normalized_name,"
                    + " similarity(t.normalized_name, :key) AS sim FROM tag t"
                    + " WHERE (t.normalized_name % :key OR (length(:key) >= 3 AND t.normalized_name LIKE :contains))"
                    + " AND " + VISIBLE
                    + " ORDER BY sim DESC, t.normalized_name, t.id LIMIT :limit) x"
                    + " ORDER BY x.sim DESC, x.normalized_name, x.id")
                    .param("key", key).param("contains", contains).param("limit", limit)
                    .query((rs, n) -> row(rs)).list();
        });
    }

    /** Whether the owner deleted a tag of this name from the vocabulary (the model must not create it again). */
    public boolean deletedByOwner(String label) {
        return jdbc.sql("SELECT count(*) FROM tag_tombstone WHERE normalized_name = :key")
                .param("key", Tag.normalize(label)).query(Long.class).single() > 0;
    }

    /** The folded names among {@code names} that the owner deleted. */
    public Set<String> deletedByOwner(Collection<String> names) {
        if (names.isEmpty()) {
            return Set.of();
        }
        List<String> keys = names.stream().map(Tag::normalize).distinct().toList();
        return new HashSet<>(jdbc.sql("SELECT normalized_name FROM tag_tombstone WHERE normalized_name = ANY (:keys)")
                .param("keys", keys.toArray(String[]::new)).query(String.class).list());
    }

    private static VocabularyTag row(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new VocabularyTag(rs.getObject("id", UUID.class), rs.getString("name"), rs.getString("description"),
                TagSource.valueOf(rs.getString("origin")), rs.getLong("books"));
    }
}
