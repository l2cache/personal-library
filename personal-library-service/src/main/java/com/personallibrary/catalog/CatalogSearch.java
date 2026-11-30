package com.personallibrary.catalog;

import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

import com.personallibrary.shared.ApiException;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * The catalog grid and its search: catalog-ready books that match {@link CatalogCriteria}, one keyset page at a time
 * (the cursor holds the position in the chosen {@link CatalogSort} and a fingerprint of the criteria). Reads
 * {@code book_card} only.
 *
 * <p>Dangling references: an author, tag or category id in the criteria that no longer exists is ignored when the
 * criteria are evaluated, in {@link #search} and {@link #count} alike, and reported in {@link Dangling} so a caller can
 * show that part of the criteria is stale. Criteria that name only dangling ids therefore do not filter by them.
 */
@Service
public class CatalogSearch {

    public static final int DEFAULT_PAGE_SIZE = 48;
    public static final int MAX_PAGE_SIZE = 200;

    /** A line of the catalog grid (the {@code book_card} read model). */
    public record BookCard(UUID id, String title, List<String> authors, String originalFilename, int pageCount,
            IndexingStatus indexingStatus, IdentificationState identificationState, Instant catalogReadyAt,
            boolean hasCover, boolean favorite, ReadingStatus readingStatus, QuestionReadiness questions, BatchHint batch,
            Instant discoveryReadyAt) {
    }

    /** One page of the catalog grid; {@code nextCursor} is null on the last page. */
    public record BookCardPage(List<BookCard> items, String nextCursor, Dangling dangling) {
    }

    /** The ids of the criteria that refer to authors, tags or categories that no longer exist. */
    public record Dangling(Set<UUID> authorIds, Set<UUID> tagIds, Set<UUID> categoryIds) {

        public static final Dangling NONE = new Dangling(Set.of(), Set.of(), Set.of());

        public boolean isEmpty() {
            return authorIds.isEmpty() && tagIds.isEmpty() && categoryIds.isEmpty();
        }
    }

    /** Which of the asked author, tag and category ids exist. */
    public record References(Set<UUID> authorIds, Set<UUID> tagIds, Set<UUID> categoryIds) {
    }

    /** A statement that selects book ids, with its bound parameters. */
    public record IdSelect(String sql, java.util.Map<String, Object> params) {
    }

    /** The criteria as they are evaluated (dangling ids removed) and what was removed. */
    public record Resolved(CatalogCriteria criteria, Dangling dangling) {
    }

    private static final String COLUMNS = "c.book_id, c.title, c.authors, c.original_filename, c.page_count, c.status,"
            + " c.identification_state, c.catalog_ready_at, c.has_cover, c.favorite, c.reading_status, c.created_at,"
            + " c.title_search, c.questions_ready_at, c.questions_space, c.questions_empty,"
            + " c.batch_submitted_at, c.batch_done, c.batch_requests, c.discovery_ready_at";

    private final JdbcClient jdbc;
    private final CriteriaReferences references;

    CatalogSearch(JdbcClient jdbc, CriteriaReferences references) {
        this.jdbc = jdbc;
        this.references = references;
    }

    /**
     * The sort used when the caller names none: by relevance for a text search, otherwise newest first. A text without
     * any letter or digit ({@code "+++"}) is no text.
     */
    public static CatalogSort defaultSort(CatalogCriteria criteria) {
        return !CatalogCriteriaSql.parse(criteria.text()).isEmpty() ? CatalogSort.RELEVANCE : CatalogSort.ADDED;
    }

    /**
     * Which of these ids exist: one query per kind, however many criteria they come from (a caller that checks many
     * saved criteria gathers their ids first).
     */
    public References existing(Set<UUID> authorIds, Set<UUID> tagIds, Set<UUID> categoryIds) {
        return new References(existingAuthors(authorIds),
                tagIds.isEmpty() ? Set.of() : references.existingTags(tagIds),
                categoryIds.isEmpty() ? Set.of() : references.existingCategories(categoryIds));
    }

    /** The ids of the criteria that are not among the {@code existing} ones. */
    public static Dangling danglingOf(CatalogCriteria criteria, References existing) {
        return new Dangling(missing(criteria.authorIds(), existing.authorIds()),
                missing(criteria.tagIds(), existing.tagIds()), missing(criteria.categoryIds(), existing.categoryIds()));
    }

    /** Removes the ids that no longer exist from the criteria and reports them. */
    public Resolved resolve(CatalogCriteria criteria) {
        Set<UUID> authors = existingAuthors(criteria.authorIds());
        Set<UUID> tags = criteria.tagIds().isEmpty() ? Set.of() : references.existingTags(criteria.tagIds());
        Set<UUID> categories = criteria.categoryIds().isEmpty() ? Set.of()
                : references.existingCategories(criteria.categoryIds());
        Dangling dangling = new Dangling(missing(criteria.authorIds(), authors), missing(criteria.tagIds(), tags),
                missing(criteria.categoryIds(), categories));
        if (dangling.isEmpty()) {
            return new Resolved(criteria, Dangling.NONE);
        }
        return new Resolved(new CatalogCriteria(criteria.version(), criteria.text(), authors, tags, categories,
                criteria.readingStatuses(), criteria.favorite(), criteria.languages(), criteria.yearFrom(),
                criteria.yearTo(), criteria.indexingStatuses()), dangling);
    }

    private Set<UUID> existingAuthors(Set<UUID> ids) {
        if (ids.isEmpty()) {
            return Set.of();
        }
        return new TreeSet<>(jdbc.sql("SELECT id FROM author WHERE id = ANY (SELECT unnest(CAST(:ids AS uuid[])))")
                .param("ids", SqlArrays.uuids(ids)).query(UUID.class).list());
    }

    private static Set<UUID> missing(Set<UUID> asked, Set<UUID> existing) {
        Set<UUID> result = new TreeSet<>(asked);
        result.removeAll(existing);
        return Collections.unmodifiableSet(result);
    }

    /** How many catalog-ready books match (dangling ids ignored, see the class comment). */
    public long count(CatalogCriteria requested) {
        CatalogCriteriaSql.Fragment filter = CatalogCriteriaSql.of(resolve(requested).criteria());
        return jdbc.sql("SELECT count(*) FROM book_card c WHERE " + filter.where()).params(filter.params())
                .query(Long.class).single();
    }

    /**
     * The ids of every catalog-ready book that matches (dangling ids ignored), newest first, as a snapshot list. For
     * large libraries prefer {@link #bookIdSelect}, which keeps the ids in the database.
     */
    public List<UUID> bookIds(CatalogCriteria requested) {
        return bookIdsOf(resolve(requested).criteria());
    }

    /** {@link #bookIds} for criteria the caller knows to be free of dangling ids (no reference check). */
    public List<UUID> bookIdsOf(CatalogCriteria criteria) {
        CatalogCriteriaSql.Fragment filter = CatalogCriteriaSql.of(criteria);
        return jdbc.sql("SELECT c.book_id FROM book_card c WHERE " + filter.where()
                + " ORDER BY c.created_at DESC, c.book_id DESC").params(filter.params()).query(UUID.class).list();
    }

    /** {@link #count} for criteria the caller knows to be free of dangling ids (no reference check). */
    public long countOf(CatalogCriteria criteria) {
        CatalogCriteriaSql.Fragment filter = CatalogCriteriaSql.of(criteria);
        return jdbc.sql("SELECT count(*) FROM book_card c WHERE " + filter.where()).params(filter.params())
                .query(Long.class).single();
    }

    /**
     * {@code SELECT c.book_id FROM book_card c WHERE ...} for the criteria exactly as given (the caller deals with
     * dangling ids), every parameter name starting with {@code paramPrefix}, to be embedded in another statement.
     */
    public IdSelect bookIdSelect(CatalogCriteria criteria, String paramPrefix) {
        CatalogCriteriaSql.Fragment filter = CatalogCriteriaSql.of(criteria, paramPrefix);
        return new IdSelect("SELECT c.book_id FROM book_card c WHERE " + filter.where(), filter.params());
    }

    /** What a citation says about a book. {@code edition} is null when none is recorded. */
    public record BookCitation(UUID id, String title, List<String> authors, String edition) {
    }

    /** The title, authors and edition of the given books in one statement; a book without a card has no entry. */
    public Map<UUID, BookCitation> citations(java.util.Collection<UUID> bookIds) {
        Map<UUID, BookCitation> result = new HashMap<>();
        if (bookIds.isEmpty()) {
            return result;
        }
        jdbc.sql("""
                SELECT c.book_id, c.title, c.authors, b.edition FROM book_card c JOIN book b ON b.id = c.book_id
                WHERE c.book_id = ANY (SELECT unnest(CAST(:ids AS uuid[])))""").param("ids", SqlArrays.uuids(bookIds))
                .query((rs, n) -> {
                    String[] authors = (String[]) rs.getArray("authors").getArray();
                    String edition = rs.getString("edition");
                    result.put(rs.getObject("book_id", UUID.class), new BookCitation(rs.getObject("book_id", UUID.class),
                            rs.getString("title"), List.of(authors), edition == null || edition.isBlank() ? null : edition));
                    return 0;
                }).list();
        return result;
    }

    /**
     * The cards of the given books, in the order of {@code bookIds}; a book without a card (not catalog-ready, or
     * unknown) is left out.
     */
    public List<BookCard> cards(List<UUID> bookIds) {
        if (bookIds.isEmpty()) {
            return List.of();
        }
        Map<UUID, BookCard> byId = new HashMap<>();
        jdbc.sql("SELECT " + COLUMNS + " FROM book_card c WHERE c.book_id = ANY (SELECT unnest(CAST(:ids AS uuid[])))")
                .param("ids", SqlArrays.uuids(bookIds)).query((rs, row) -> {
                    BookCard card = card(rs);
                    byId.put(card.id(), card);
                    return null;
                }).list();
        return bookIds.stream().map(byId::get).filter(Objects::nonNull).toList();
    }

    /**
     * @param sort   null for {@link #defaultSort}
     * @param cursor {@code nextCursor} of the previous page, null for the first page; it is bound to the criteria and
     *               the sort of that page
     * @param limit  page size, 1 to {@value #MAX_PAGE_SIZE}
     * @throws ApiException {@code CURSOR_INVALID}, {@code CURSOR_MISMATCH} (the cursor belongs to other criteria or
     *                      another sort), {@code LIMIT_INVALID} (all 400)
     */
    public BookCardPage search(CatalogCriteria requested, CatalogSort sort, String cursor, int limit) {
        if (limit < 1 || limit > MAX_PAGE_SIZE) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "LIMIT_INVALID",
                    "The limit must be between 1 and " + MAX_PAGE_SIZE);
        }
        Resolved resolved = resolve(requested);
        CatalogCriteriaSql.Fragment filter = CatalogCriteriaSql.of(resolved.criteria());
        // relevance needs a text; without one the default order applies (a text of symbols only is no text)
        CatalogSort order = sort == null || sort == CatalogSort.RELEVANCE && filter.score() == null
                ? defaultSort(requested) : sort;
        String fingerprint = fingerprint(requested);
        Position after = cursor == null ? null : Position.decode(cursor, order, fingerprint);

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
            cursors.add(Position.encode(order, fingerprint, rs.getObject("created_at", OffsetDateTime.class),
                    rs.getString("title_search"), rs.getDouble("score"), rs.getObject("book_id", UUID.class)));
            return null;
        }).list();
        if (cards.size() <= limit) {
            return new BookCardPage(List.copyOf(cards), null, resolved.dangling());
        }
        return new BookCardPage(List.copyOf(cards.subList(0, limit)), cursors.get(limit - 1), resolved.dangling());
    }

    /** A short stable digest of the criteria as asked (sets are sorted, so equal criteria give equal digests). */
    private static String fingerprint(CatalogCriteria criteria) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256")
                    .digest(criteria.toString().getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash, 0, 8);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static BookCard card(java.sql.ResultSet rs) throws SQLException {
        return new BookCard(rs.getObject("book_id", UUID.class), rs.getString("title"),
                List.of((String[]) rs.getArray("authors").getArray()), rs.getString("original_filename"),
                rs.getInt("page_count"), IndexingStatus.valueOf(rs.getString("status")),
                IdentificationState.valueOf(rs.getString("identification_state")),
                rs.getObject("catalog_ready_at", OffsetDateTime.class).toInstant(), rs.getBoolean("has_cover"),
                rs.getBoolean("favorite"), ReadingStatus.valueOf(rs.getString("reading_status")),
                QuestionReadiness.of(rs.getString("questions_space"),
                        rs.getObject("questions_ready_at", OffsetDateTime.class), rs.getBoolean("questions_empty")),
                BatchHint.of(rs.getObject("batch_submitted_at", OffsetDateTime.class),
                        (Integer) rs.getObject("batch_done"), (Integer) rs.getObject("batch_requests")),
                rs.getObject("discovery_ready_at", OffsetDateTime.class) == null ? null
                        : rs.getObject("discovery_ready_at", OffsetDateTime.class).toInstant());
    }

    /** A decoded cursor: the sort key (text form) and the book id. It carries the sort and the criteria digest. */
    private record Position(String key, UUID id) {

        static String encode(CatalogSort sort, String fingerprint, OffsetDateTime created, String title, double score,
                UUID id) {
            String key = switch (sort) {
                case ADDED -> created.toInstant().toString();
                case TITLE -> title;
                case RELEVANCE -> Double.toString(score);
            };
            String text = sort + "|" + URLEncoder.encode(key, StandardCharsets.UTF_8) + "|" + id + "|" + fingerprint;
            return Base64.getUrlEncoder().withoutPadding().encodeToString(text.getBytes(StandardCharsets.UTF_8));
        }

        static Position decode(String cursor, CatalogSort expected, String fingerprint) {
            Position position;
            String[] parts;
            try {
                parts = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8).split("[|]", -1);
                if (parts.length != 4) {
                    throw new IllegalArgumentException("not a cursor");
                }
                position = new Position(URLDecoder.decode(parts[1], StandardCharsets.UTF_8), UUID.fromString(parts[2]));
                position.validate(CatalogSort.valueOf(parts[0]));
            } catch (RuntimeException e) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "CURSOR_INVALID", "The cursor is not valid");
            }
            if (!parts[0].equals(expected.name()) || !parts[3].equals(fingerprint)) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "CURSOR_MISMATCH",
                        "The cursor belongs to other criteria or another sort; start again from the first page");
            }
            return position;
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
