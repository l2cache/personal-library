package com.personallibrary;

import java.util.List;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * An independent statement of what the organization facets of every {@code book_card} must be, computed from the
 * source tables only. {@link FacetConsistencyExtension} applies it after every integration test, so a code path that
 * writes {@code reading_state}, {@code book_tag}, {@code book_category}, {@code category} or {@code tag} without
 * refreshing the card fails the test that did it.
 */
public final class FacetConsistency {

    private static final String VIOLATIONS = """
            SELECT c.book_id FROM book_card c
            WHERE c.favorite IS DISTINCT FROM
                      coalesce((SELECT rs.favorite FROM reading_state rs WHERE rs.book_id = c.book_id), false)
               OR c.reading_status IS DISTINCT FROM
                      coalesce((SELECT rs.reading_status FROM reading_state rs WHERE rs.book_id = c.book_id), 'UNREAD')
               OR ARRAY(SELECT unnest(c.tag_ids) ORDER BY 1) IS DISTINCT FROM
                      ARRAY(SELECT DISTINCT bt.tag_id FROM book_tag bt
                            WHERE bt.book_id = c.book_id AND NOT bt.rejected_by_user ORDER BY 1)
               OR ARRAY(SELECT unnest(c.category_ids) ORDER BY 1) IS DISTINCT FROM
                      ARRAY(SELECT x FROM (
                                SELECT bc.category_id AS x FROM book_category bc
                                WHERE bc.book_id = c.book_id AND NOT bc.rejected_by_user
                                UNION
                                SELECT cat.parent_id FROM book_category bc JOIN category cat ON cat.id = bc.category_id
                                WHERE bc.book_id = c.book_id AND NOT bc.rejected_by_user
                                  AND cat.parent_id IS NOT NULL) u ORDER BY x)
            ORDER BY c.book_id""";

    private FacetConsistency() {
    }

    /** The books whose card disagrees with the sources of its facets. */
    public static List<UUID> violations(JdbcClient jdbc) {
        return jdbc.sql(VIOLATIONS).query(UUID.class).list();
    }
}
