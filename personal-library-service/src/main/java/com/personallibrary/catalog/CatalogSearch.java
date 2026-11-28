package com.personallibrary.catalog;

import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.UUID;

import com.personallibrary.shared.ApiException;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * The catalog grid and its search: catalog-ready books that match {@link CatalogCriteria}, one keyset page at a time
 * (the cursor holds the position in the chosen {@link CatalogSort}). Reads {@code book_card} only.
 */
@Service
public class CatalogSearch {

    public static final int DEFAULT_PAGE_SIZE = 48;
    public static final int MAX_PAGE_SIZE = 200;

    /** A line of the catalog grid (the {@code book_card} read model). */
    public record BookCard(UUID id, String title, List<String> authors, String originalFilename, int pageCount,
            IndexingStatus indexingStatus, IdentificationState identificationState, Instant catalogReadyAt,
            boolean hasCover, boolean favorite, ReadingStatus readingStatus) {
    }

    /** One page of the catalog grid; {@code nextCursor} is null on the last page. */
    public record BookCardPage(List<BookCard> items, String nextCursor) {
    }

    private static final String COLUMNS = "c.book_id, c.title, c.authors, c.original_filename, c.page_count, c.status,"
            + " c.identification_state, c.catalog_ready_at, c.has_cover, c.favorite, c.reading_status, c.created_at,"
            + " c.title_search";

    private final JdbcClient jdbc;

    CatalogSearch(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** The sort used when the caller names none: by relevance for a text search, otherwise newest first. */
    public static CatalogSort defaultSort(CatalogCriteria criteria) {
        return CatalogCriteriaSql.tsquery(criteria.text()) != null ? CatalogSort.RELEVANCE : CatalogSort.ADDED;
    }

    /** How many catalog-ready books match. */
    public long count(CatalogCriteria criteria) {
        CatalogCriteriaSql.Fragment filter = CatalogCriteriaSql.of(criteria);
        return jdbc.sql("SELECT count(*) FROM book_card c WHERE " + filter.where()).params(filter.params())
                .query(Long.class).single();
    }

    /**
     * @param sort   null for {@link #defaultSort}
     * @param cursor {@code nextCursor} of the previous page (same criteria and sort), null for the first page
     * @param limit  page size, 1 to {@value #MAX_PAGE_SIZE}
     * @throws ApiException {@code CURSOR_INVALID}, {@code LIMIT_INVALID}, {@code SORT_INVALID} (all 400)
     */
    public BookCardPage search(CatalogCriteria criteria, CatalogSort sort, String cursor, int limit) {
        if (limit < 1 || limit > MAX_PAGE_SIZE) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "LIMIT_INVALID",
                    "The limit must be between 1 and " + MAX_PAGE_SIZE);
        }
        CatalogSort order = sort != null ? sort : defaultSort(criteria);
        CatalogCriteriaSql.Fragment filter = CatalogCriteriaSql.of(criteria);
        if (order == CatalogSort.RELEVANCE && filter.score() == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "SORT_INVALID",
                    "Sorting by relevance needs a search text");
        }
        Position after = cursor == null ? null : Position.decode(cursor, order);

        StringBuilder sql = new StringBuilder();
        switch (order) {
            case ADDED -> {
                sql.append("SELECT ").append(COLUMNS).append(", 0.0 AS score FROM book_card c WHERE ")
                        .append(filter.where());
                if (after != null) {
                    sql.append(" AND (c.created_at, c.book_id) < (:afterCreated, :afterId)");
                }
                sql.append(" ORDER BY c.created_at DESC, c.book_id DESC");
            }
            case TITLE -> {
                sql.append("SELECT ").append(COLUMNS).append(", 0.0 AS score FROM book_card c WHERE ")
                        .append(filter.where());
                if (after != null) {
                    sql.append(" AND (c.title_search, c.book_id) > (:afterTitle, :afterId)");
                }
                sql.append(" ORDER BY c.title_search ASC, c.book_id ASC");
            }
            case RELEVANCE -> {
                sql.append("SELECT * FROM (SELECT ").append(COLUMNS).append(", ").append(filter.score())
                        .append(" AS score FROM book_card c WHERE ").append(filter.where()).append(") s");
                if (after != null) {
                    sql.append(" WHERE (s.score, s.book_id) < (:afterScore, :afterId)");
                }
                sql.append(" ORDER BY s.score DESC, s.book_id DESC");
            }
        }
        sql.append(" LIMIT :limit");

        JdbcClient.StatementSpec spec = jdbc.sql(sql.toString()).params(filter.params()).param("limit", limit + 1);
        if (after != null) {
            spec = after.bind(spec, order);
        }
        List<BookCard> cards = new ArrayList<>();
        List<String> cursors = new ArrayList<>();
        spec.query((rs, row) -> {
            cards.add(card(rs));
            cursors.add(Position.encode(order, rs.getObject("created_at", OffsetDateTime.class),
                    rs.getString("title_search"), rs.getDouble("score"), rs.getObject("book_id", UUID.class)));
            return null;
        }).list();
        if (cards.size() <= limit) {
            return new BookCardPage(List.copyOf(cards), null);
        }
        return new BookCardPage(List.copyOf(cards.subList(0, limit)), cursors.get(limit - 1));
    }

    private static BookCard card(java.sql.ResultSet rs) throws SQLException {
        return new BookCard(rs.getObject("book_id", UUID.class), rs.getString("title"),
                List.of((String[]) rs.getArray("authors").getArray()), rs.getString("original_filename"),
                rs.getInt("page_count"), IndexingStatus.valueOf(rs.getString("status")),
                IdentificationState.valueOf(rs.getString("identification_state")),
                rs.getObject("catalog_ready_at", OffsetDateTime.class).toInstant(), rs.getBoolean("has_cover"),
                rs.getBoolean("favorite"), ReadingStatus.valueOf(rs.getString("reading_status")));
    }

    /** A decoded cursor: the sort key (text form) and the book id. */
    private record Position(String key, UUID id) {

        static String encode(CatalogSort sort, OffsetDateTime created, String title, double score, UUID id) {
            String key = switch (sort) {
                case ADDED -> created.toInstant().toString();
                case TITLE -> title;
                case RELEVANCE -> Double.toString(score);
            };
            String text = sort + "|" + URLEncoder.encode(key, StandardCharsets.UTF_8) + "|" + id;
            return Base64.getUrlEncoder().withoutPadding().encodeToString(text.getBytes(StandardCharsets.UTF_8));
        }

        static Position decode(String cursor, CatalogSort expected) {
            try {
                String[] parts = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8)
                        .split("[|]", -1);
                if (parts.length != 3 || CatalogSort.valueOf(parts[0]) != expected) {
                    throw new IllegalArgumentException("cursor of another order");
                }
                Position position = new Position(URLDecoder.decode(parts[1], StandardCharsets.UTF_8),
                        UUID.fromString(parts[2]));
                position.validate(expected);
                return position;
            } catch (RuntimeException e) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "CURSOR_INVALID", "The cursor is not valid");
            }
        }

        private void validate(CatalogSort sort) {
            switch (sort) {
                case ADDED -> Instant.parse(key);
                case RELEVANCE -> Double.parseDouble(key);
                case TITLE -> {
                }
            }
        }

        JdbcClient.StatementSpec bind(JdbcClient.StatementSpec spec, CatalogSort sort) {
            return switch (sort) {
                case ADDED -> spec.param("afterCreated", OffsetDateTime.ofInstant(Instant.parse(key), ZoneOffset.UTC))
                        .param("afterId", id);
                case TITLE -> spec.param("afterTitle", key).param("afterId", id);
                case RELEVANCE -> spec.param("afterScore", Double.parseDouble(key)).param("afterId", id);
            };
        }
    }
}
