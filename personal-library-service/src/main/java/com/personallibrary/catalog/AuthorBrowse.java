package com.personallibrary.catalog;

import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.UUID;

import com.personallibrary.shared.ApiException;
import com.personallibrary.shared.TextFolding;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * Browse by author: the authors of catalog-ready books with the number of those books, ordered by sort name
 * ("Evans, Eric"), keyset-paged. The books of an author are {@code CatalogCriteria.authorIds}.
 */
@Service
public class AuthorBrowse {

    public static final int DEFAULT_PAGE_SIZE = 100;
    public static final int MAX_PAGE_SIZE = 500;

    public record AuthorSummary(UUID id, String displayName, String sortName, long bookCount) {
    }

    public record AuthorPage(List<AuthorSummary> items, String nextCursor) {
    }

    private final JdbcClient jdbc;

    AuthorBrowse(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * @param text   optional part of a name (accents, case and periods ignored)
     * @param cursor {@code nextCursor} of the previous page
     * @throws ApiException {@code LIMIT_INVALID}, {@code CURSOR_INVALID} (400)
     */
    public AuthorPage list(String text, String cursor, int limit) {
        if (limit < 1 || limit > MAX_PAGE_SIZE) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "LIMIT_INVALID",
                    "The limit must be between 1 and " + MAX_PAGE_SIZE);
        }
        StringBuilder sql = new StringBuilder("""
                SELECT a.id, a.display_name, a.sort_name, count(DISTINCT c.book_id) AS books
                FROM author a
                JOIN book_author ba ON ba.author_id = a.id
                JOIN book_card c ON c.book_id = ba.book_id
                WHERE TRUE""");
        String name = text == null || TextFolding.clean(text).isEmpty() ? null : Author.normalize(TextFolding.clean(text));
        if (name != null) {
            sql.append(" AND position(:name IN a.normalized_name) > 0");
        }
        String[] position = cursor == null ? null : decode(cursor);
        if (position != null) {
            sql.append(" AND (a.sort_name, a.id) > (:afterName, :afterId)");
        }
        sql.append(" GROUP BY a.id ORDER BY a.sort_name, a.id LIMIT :limit");
        JdbcClient.StatementSpec spec = jdbc.sql(sql.toString()).param("limit", limit + 1);
        if (name != null) {
            spec = spec.param("name", name);
        }
        if (position != null) {
            spec = spec.param("afterName", position[0]).param("afterId", UUID.fromString(position[1]));
        }
        List<AuthorSummary> items = new ArrayList<>(spec.query((rs, row) -> new AuthorSummary(
                rs.getObject("id", UUID.class), rs.getString("display_name"), rs.getString("sort_name"),
                rs.getLong("books"))).list());
        if (items.size() <= limit) {
            return new AuthorPage(List.copyOf(items), null);
        }
        AuthorSummary last = items.get(limit - 1);
        return new AuthorPage(List.copyOf(items.subList(0, limit)), encode(last.sortName(), last.id()));
    }

    public static final int MAX_IDS = 50;

    /**
     * The authors with the given ids that have catalog-ready books, by sort name; how a client shows the names of ids
     * it holds.
     *
     * @throws ApiException {@code LIMIT_INVALID} (400) for more than {@value #MAX_IDS} ids
     */
    public List<AuthorSummary> byIds(java.util.Collection<UUID> ids) {
        if (ids.size() > MAX_IDS) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "LIMIT_INVALID",
                    "At most " + MAX_IDS + " authors can be asked for by id");
        }
        return jdbc.sql("""
                SELECT a.id, a.display_name, a.sort_name, count(DISTINCT c.book_id) AS books
                FROM author a
                JOIN book_author ba ON ba.author_id = a.id
                JOIN book_card c ON c.book_id = ba.book_id
                WHERE a.id = ANY (CAST(:ids AS uuid[])) GROUP BY a.id ORDER BY a.sort_name, a.id""")
                .param("ids", SqlArrays.uuids(ids))
                .query((rs, row) -> new AuthorSummary(rs.getObject("id", UUID.class), rs.getString("display_name"),
                        rs.getString("sort_name"), rs.getLong("books")))
                .list();
    }

    /** @throws ApiException {@code AUTHOR_NOT_FOUND} (404), also for an author without catalog-ready books */
    public AuthorSummary get(UUID id) {
        return jdbc.sql("""
                SELECT a.id, a.display_name, a.sort_name, count(DISTINCT c.book_id) AS books
                FROM author a
                JOIN book_author ba ON ba.author_id = a.id
                JOIN book_card c ON c.book_id = ba.book_id
                WHERE a.id = :id GROUP BY a.id""")
                .param("id", id)
                .query((rs, row) -> new AuthorSummary(rs.getObject("id", UUID.class), rs.getString("display_name"),
                        rs.getString("sort_name"), rs.getLong("books")))
                .optional()
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "AUTHOR_NOT_FOUND",
                        "No author with id " + id));
    }

    private static String encode(String sortName, UUID id) {
        String text = URLEncoder.encode(sortName, StandardCharsets.UTF_8) + "|" + id;
        return Base64.getUrlEncoder().withoutPadding().encodeToString(text.getBytes(StandardCharsets.UTF_8));
    }

    private static String[] decode(String cursor) {
        try {
            String[] parts = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8).split("[|]", -1);
            if (parts.length != 2) {
                throw new IllegalArgumentException();
            }
            UUID.fromString(parts[1]);
            return new String[] {URLDecoder.decode(parts[0], StandardCharsets.UTF_8), parts[1]};
        } catch (RuntimeException e) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "CURSOR_INVALID", "The cursor is not valid");
        }
    }
}
