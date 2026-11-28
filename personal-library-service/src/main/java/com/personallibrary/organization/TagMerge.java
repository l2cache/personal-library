package com.personallibrary.organization;

import java.util.List;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Merges one tag into another: every book that shows or rejected the source tag gets the target instead, and the
 * source tag is deleted. Only SQL over {@code book_tag} and {@code tag}, so a database migration can use it too.
 *
 * <p>Where a book has a row for both tags with the same source, the rows become one: the tag stays shown if either row
 * showed it (a rejection is kept only when both rows were rejected), the higher confidence and the model call that
 * is known win. Rows with another source (an owner tag next to a model tag) stay side by side, as for any tag.
 */
public final class TagMerge {

    private TagMerge() {
    }

    /**
     * @return the ids of the books whose tags changed, for the caller to refresh their cards
     */
    public static List<UUID> apply(JdbcClient jdbc, UUID source, UUID target) {
        List<UUID> bookIds = jdbc.sql("SELECT DISTINCT book_id FROM book_tag WHERE tag_id = :id ORDER BY book_id")
                .param("id", source).query(UUID.class).list();
        jdbc.sql("""
                INSERT INTO book_tag (book_id, tag_id, source, confidence, rejected_by_user, llm_call_id)
                SELECT book_id, :target, source, confidence, rejected_by_user, llm_call_id
                FROM book_tag WHERE tag_id = :source
                ON CONFLICT (book_id, tag_id, source) DO UPDATE SET
                    rejected_by_user = book_tag.rejected_by_user AND EXCLUDED.rejected_by_user,
                    confidence = greatest(book_tag.confidence, EXCLUDED.confidence),
                    llm_call_id = coalesce(book_tag.llm_call_id, EXCLUDED.llm_call_id)""")
                .param("source", source).param("target", target).update();
        jdbc.sql("DELETE FROM book_tag WHERE tag_id = :source").param("source", source).update();
        jdbc.sql("DELETE FROM tag WHERE id = :source").param("source", source).update();
        return bookIds;
    }
}
