package com.personallibrary.retrieval.internal;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.personallibrary.model.CallContext;
import com.personallibrary.model.EmbeddingGateway;
import com.personallibrary.processing.EmbeddingSpace;
import com.personallibrary.processing.EmbeddingSpaces;
import com.personallibrary.processing.SectionTree.Kind;
import com.personallibrary.retrieval.Passage;
import com.personallibrary.retrieval.PassageScope;
import com.personallibrary.retrieval.PassageSearch;
import com.personallibrary.retrieval.SearchOptions;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * {@link PassageSearch} over the {@code chunk} tables. Every statement carries the scope, the space and the readiness
 * condition itself; nothing is filtered after the fact except the order of an index scan.
 *
 * <p>The vector leg orders by {@code embedding::vector(N) <=> query} ({@code halfvec} above 2000 dimensions) with the space id written into the statement as a
 * literal, which is what the space's partial HNSW index matches ({@link EmbeddingSpaces}); with
 * {@code hnsw.iterative_scan = relaxed_order} the index keeps scanning until the filters (scope, kind, readiness)
 * leave enough rows, and the result is sorted by distance afterwards because that mode may deliver slightly out of
 * order.
 *
 * <p>{@link #hybrid} is the candidate pool of {@link UnionPool}: the vector leg's best and the full-text leg's best
 * ({@link PoolProperties}), the similarity of the full-text-only passages read in one statement.
 */
@Service
class JdbcPassageSearch implements PassageSearch {

    private static final String COLUMNS = """
            c.id, c.book_id, c.section_id, c.section_kind, c.section_title, c.heading_path, c.text, c.char_start,
            c.core_start, c.char_end, c.page_start, c.page_end, c.label_start, c.label_end, c.ordinal,
            cs.text_generation""";

    private final JdbcClient jdbc;
    private final EmbeddingSpaces spaces;
    private final EmbeddingGateway embeddings;
    private final TransactionTemplate transaction;

    private final long exactLimit;
    private final PoolProperties pool;

    JdbcPassageSearch(JdbcClient jdbc, EmbeddingSpaces spaces, EmbeddingGateway embeddings,
            PlatformTransactionManager transactionManager, PoolProperties pool,
            @org.springframework.beans.factory.annotation.Value("${personal-library.retrieval.exact-scan-limit:3000}")
            long exactLimit) {
        this.exactLimit = exactLimit;
        this.pool = pool;
        this.jdbc = jdbc;
        this.spaces = spaces;
        this.embeddings = embeddings;
        this.transaction = new TransactionTemplate(transactionManager);
        this.transaction.setReadOnly(true);
    }

    @Override
    public List<Passage> vector(PassageScope scope, float[] queryVector, SearchOptions options) {
        EmbeddingSpace space = space(options);
        return vectorLeg(scope, space, queryVector, options.limit(), options);
    }

    @Override
    public List<Passage> vector(PassageScope scope, String queryText, SearchOptions options) {
        EmbeddingSpace space = space(options);
        return vectorLeg(scope, space, embedQuery(space, queryText), options.limit(), options);
    }

    @Override
    public List<Passage> fullText(PassageScope scope, String queryText, SearchOptions options) {
        return textLeg(scope, space(options), queryText, options.limit(), options);
    }

    @Override
    public List<Passage> hybrid(PassageScope scope, String queryText, SearchOptions options) {
        EmbeddingSpace space = space(options);
        return hybrid(scope, space, queryText, embedQuery(space, queryText), options);
    }

    @Override
    public List<Passage> hybrid(PassageScope scope, String queryText, float[] queryVector, SearchOptions options) {
        return hybrid(scope, space(options), queryText, queryVector, options);
    }

    @Override
    public List<Passage> chunks(PassageScope scope, java.util.Collection<UUID> chunkIds) {
        if (chunkIds.isEmpty()) {
            return List.of();
        }
        Resolved resolved = resolve(scope, spaces.active());
        if (resolved.books().isEmpty()) {
            return List.of();
        }
        String ids = String.join(",", chunkIds.stream().map(UUID::toString).toList());
        return read("c.id = ANY (SELECT unnest(CAST(string_to_array(:q_ids, ',') AS uuid[])))", resolved,
                Map.of("q_ids", ids), "");
    }

    @Override
    public List<Passage> span(PassageScope scope, UUID bookId, long charStart, long charEnd, int offset, int limit) {
        Resolved resolved = resolve(scope, spaces.active());
        if (!resolved.books().contains(bookId)) {
            return List.of();
        }
        return read("c.book_id = :q_book AND c.core_start >= :q_start AND c.core_start < :q_end", resolved,
                Map.of("q_book", bookId, "q_start", charStart, "q_end", charEnd),
                " OFFSET " + Math.max(0, offset) + " LIMIT " + Math.max(1, limit));
    }

    /** The chunks that fit {@code condition} inside the resolved scope, in reading order. */
    private List<Passage> read(String condition, Resolved resolved, Map<String, Object> params, String tail) {
        String sql = "SELECT " + COLUMNS + " FROM chunk c JOIN chunk_set cs ON cs.book_id = c.book_id WHERE " + BOOKS
                + " AND " + condition + " AND " + resolved.extra() + " ORDER BY c.book_id, c.ordinal" + tail;
        return transaction.execute(tx -> {
            var statement = jdbc.sql(sql).param("q_books", csv(resolved.books()));
            for (var param : params.entrySet()) {
                statement = statement.param(param.getKey(), param.getValue());
            }
            if (resolved.params().containsKey("scope_start")) {
                statement = statement.param("scope_start", resolved.params().get("scope_start"))
                        .param("scope_end", resolved.params().get("scope_end"));
            }
            return statement.query((rs, n) -> passage(rs, 0)).list();
        });
    }

    private List<Passage> hybrid(PassageScope scope, EmbeddingSpace space, String queryText, float[] vector,
            SearchOptions options) {
        int size = options.candidates();
        List<Passage> vectorHits = vectorLeg(scope, space, vector, pool.vectorShare(size), options);
        List<Passage> textHits = queryText == null || queryText.isBlank() ? List.of()
                : textLeg(scope, space, queryText, pool.textShare(size), options);
        Map<UUID, Double> similarity = similarities(space, vector, textOnly(vectorHits, textHits));
        List<Passage> merged = UnionPool.merge(vectorHits, textHits, similarity, size);
        return merged.size() > options.limit() ? List.copyOf(merged.subList(0, options.limit())) : merged;
    }

    /** The chunks of the full-text leg that the vector leg did not find: their similarity is looked up. */
    static List<UUID> textOnly(List<Passage> vectorHits, List<Passage> textHits) {
        java.util.Set<UUID> inVector = new java.util.HashSet<>();
        vectorHits.forEach(p -> inVector.add(p.chunkId()));
        return textHits.stream().map(Passage::chunkId).filter(id -> !inVector.contains(id)).toList();
    }

    @Override
    public Map<UUID, Double> similarities(float[] queryVector, SearchOptions options, java.util.Collection<UUID> chunkIds) {
        if (chunkIds.isEmpty()) {
            return Map.of();
        }
        EmbeddingSpace space = space(options);
        if (queryVector.length != space.dimensions()) {
            throw new IllegalArgumentException("The query vector has " + queryVector.length + " dimensions, the space "
                    + space.key() + " has " + space.dimensions());
        }
        return similarities(space, queryVector, chunkIds);
    }

    /** One statement for all chunks: 1 minus the cosine distance, the number the vector leg reports. */
    private Map<UUID, Double> similarities(EmbeddingSpace space, float[] vector, java.util.Collection<UUID> chunkIds) {
        if (chunkIds.isEmpty()) {
            return Map.of();
        }
        String sql = "SELECT ce.chunk_id, " + distance(space) + " AS distance FROM chunk_embedding ce WHERE ce.space_id = "
                + space.id() + " AND ce.chunk_id = ANY (SELECT unnest(CAST(string_to_array(:q_ids, ',') AS uuid[])))";
        String ids = String.join(",", chunkIds.stream().map(UUID::toString).toList());
        return transaction.execute(tx -> {
            Map<UUID, Double> result = new LinkedHashMap<>();
            jdbc.sql(sql).param("q_vector", literal(vector)).param("q_ids", ids).query((rs, n) -> {
                result.put(rs.getObject(1, UUID.class), 1 - rs.getDouble(2));
                return 0;
            }).list();
            return result;
        });
    }

    // ----- legs

    /**
     * Scopes with at most this many chunks are searched exactly (every vector compared, about 6.5 microseconds a
     * chunk at 1,024 dimensions); larger ones use HNSW (about 10 to 20 ms however large the scope). Measured on 60
     * books of 1,500 chunks ({@code ScopedSearchTimingIT}): the two cost the same at about 1,500 to 3,000 chunks, the
     * exact scan is slower from there on (97 against 74 ms at 15,000 chunks, 230 against 70 ms at 67,500).
     */
    static final long DEFAULT_EXACT_LIMIT = 3_000;

    /**
     * Scopes with at most this many chunks count the matches of every term of a question in one pass over their
     * chunks; larger ones count each term separately in the full-text index, up to {@link #TERM_COUNT_CAP}.
     */
    static final long SINGLE_PASS_CHUNKS = 20_000;

    /**
     * The books as ONE bind parameter (a comma separated text read back as {@code uuid[]}): a statement never has a
     * bind per book, whatever the size of the library (a driver allows 65,535 binds in all).
     */
    static final String BOOKS = "c.book_id = ANY (SELECT unnest(CAST(string_to_array(:q_books, ',') AS uuid[])))";

    static String csv(List<UUID> books) {
        StringBuilder text = new StringBuilder(books.size() * 37);
        for (UUID book : books) {
            if (text.length() > 0) {
                text.append(',');
            }
            text.append(book);
        }
        return text.toString();
    }

    /** The books a scope holds that are ready in the space, how many chunks they have and what else restricts. */
    private record Resolved(List<UUID> books, long chunks, String extra, Map<String, Object> params) {
    }

    private Resolved resolve(PassageScope scope, EmbeddingSpace space) {
        Map<String, Object> params = new LinkedHashMap<>();
        String extra = "TRUE";
        String condition = switch (scope) {
            case PassageScope.Books books -> {
                if (books.bookIds().isEmpty()) {
                    yield "FALSE";
                }
                params.put("scope_books", csv(books.bookIds()));
                yield "cs.book_id = ANY (SELECT unnest(CAST(string_to_array(:scope_books, ',') AS uuid[])))";
            }
            case PassageScope.BooksWhere where -> {
                params.putAll(where.predicate().params());
                yield "(" + where.predicate().sql() + ")";
            }
            case PassageScope.Span span -> {
                params.put("scope_book", span.bookId());
                params.put("scope_generation", span.textGeneration());
                yield "cs.book_id = :scope_book AND cs.text_generation = :scope_generation";
            }
            case PassageScope.Library library -> "TRUE";
        };
        if (scope instanceof PassageScope.Span span) {
            extra = "c.core_start >= :scope_start AND c.core_start < :scope_end";
            params.put("scope_start", span.charStart());
            params.put("scope_end", span.charEnd());
        }
        var statement = jdbc.sql("SELECT cs.book_id, cs.chunk_count FROM chunk_set cs JOIN book_embedding_state st"
                + " ON st.book_id = cs.book_id AND st.space_id = " + space.id() + " AND st.ready_at IS NOT NULL"
                + " WHERE " + condition);
        for (var param : params.entrySet()) {
            statement = statement.param(param.getKey(), param.getValue());
        }
        List<UUID> books = new ArrayList<>();
        long[] chunks = {0};
        statement.query((rs, n) -> {
            books.add(rs.getObject(1, UUID.class));
            chunks[0] += rs.getInt(2);
            return 0;
        }).list();
        return new Resolved(books, chunks[0], extra, params);
    }

    private List<Passage> vectorLeg(PassageScope scope, EmbeddingSpace space, float[] vector, int limit,
            SearchOptions options) {
        if (vector.length != space.dimensions()) {
            throw new IllegalArgumentException("The query vector has " + vector.length + " dimensions, the space "
                    + space.key() + " has " + space.dimensions());
        }
        Resolved resolved = resolve(scope, space);
        if (resolved.books().isEmpty()) {
            return List.of();
        }
        List<Object[]> rows = null;
        if (resolved.chunks() > exactLimit && !(scope instanceof PassageScope.Span)) {
            rows = approximate(resolved, space, vector, limit, options);
        }
        if (rows == null) {
            rows = exact(scope, resolved, space, vector, limit, options);
        }
        List<Object[]> sorted = new ArrayList<>(rows);
        sorted.sort(Comparator.comparingDouble(r -> (Double) r[1]));
        List<Passage> result = new ArrayList<>();
        for (int i = 0; i < sorted.size(); i++) {
            result.add(withScore((Passage) sorted.get(i)[0], 1 - (Double) sorted.get(i)[1], i + 1, null));
        }
        return result;
    }

    private static String distance(EmbeddingSpace space) {
        return EmbeddingSpaces.vectorExpression(space) + " <=> CAST(:q_vector AS " + EmbeddingSpaces.sqlType(space)
                + ")";
    }

    /**
     * Every vector of the scope compared. {@code + 0} keeps the planner from using the HNSW index here: its scan would
     * not see the scope condition of the join and could return too few rows.
     */
    private List<Object[]> exact(PassageScope scope, Resolved resolved, EmbeddingSpace space, float[] vector,
            int limit, SearchOptions options) {
        String distance = distance(space);
        String sql = "SELECT " + COLUMNS + ", " + distance + " AS distance FROM chunk c JOIN chunk_set cs ON cs.book_id = c.book_id"
                + " JOIN chunk_embedding ce ON ce.chunk_id = c.id AND ce.space_id = " + space.id() + " WHERE " + BOOKS
                + " AND c.section_kind IN (:q_kinds) AND " + resolved.extra() + " ORDER BY (" + distance
                + ") + 0 LIMIT " + limit;
        return transaction.execute(tx -> {
            var statement = jdbc.sql(sql).param("q_vector", literal(vector)).param("q_books", csv(resolved.books()))
                    .param("q_kinds", options.kinds().stream().map(Kind::name).toList());
            if (scope instanceof PassageScope.Span) {
                statement = statement.param("scope_start", resolved.params().get("scope_start"))
                        .param("scope_end", resolved.params().get("scope_end"));
            }
            return statement.query((rs, n) -> new Object[] {passage(rs, 0), rs.getDouble("distance")}).list();
        });
    }

    /**
     * The space's HNSW index with the scope as a condition of the index scan ({@code ce.book_id}, which the iterative
     * scan follows until it has enough rows). The kind filter is applied to the candidates, so the number of candidates
     * grows (x4, up to {@link #APPROXIMATE_CAP}) until {@code limit} of them pass it or the index has no more. A search
     * that still has fewer than {@code limit} rows then returns null and the caller scans exactly: a search returns
     * {@code limit} rows whenever that many matching rows exist.
     */
    private List<Object[]> approximate(Resolved resolved, EmbeddingSpace space, float[] vector, int limit,
            SearchOptions options) {
        String distance = distance(space);
        int fetch = limit * 3 + 20;
        while (true) {
            int candidates = fetch;
            String sql = "WITH k AS MATERIALIZED (SELECT ce.chunk_id, " + distance + " AS distance FROM chunk_embedding ce"
                    + " WHERE ce.space_id = " + space.id() + " AND ce.book_id = ANY (SELECT unnest(CAST(string_to_array(:q_books, ',') AS uuid[]))) ORDER BY " + distance
                    + " LIMIT " + candidates + ") SELECT kn.n, x.* FROM (SELECT count(*) AS n FROM k) kn"
                    + " LEFT JOIN LATERAL (SELECT " + COLUMNS + ", k.distance FROM k JOIN chunk c ON c.id = k.chunk_id"
                    + " JOIN chunk_set cs ON cs.book_id = c.book_id WHERE c.section_kind IN (:q_kinds) ORDER BY k.distance LIMIT " + limit + ") x ON TRUE";
            record Answer(int candidates, List<Object[]> rows) {
            }
            Answer answer = transaction.execute(tx -> {
                jdbc.sql("SELECT set_config('hnsw.iterative_scan', 'relaxed_order', true),"
                        + " set_config('hnsw.ef_search', '" + Math.min(1000, Math.max(200, candidates * 4)) + "', true),"
                        + " set_config('hnsw.max_scan_tuples', '" + MAX_SCAN_TUPLES + "', true)")
                        .query((rs, n) -> 0).list();
                int[] seen = {0};
                List<Object[]> rows = new ArrayList<>();
                jdbc.sql(sql).param("q_vector", literal(vector)).param("q_books", csv(resolved.books()))
                        .param("q_kinds", options.kinds().stream().map(Kind::name).toList()).query((rs, n) -> {
                            seen[0] = rs.getInt("n");
                            if (rs.getObject("id") != null) {
                                rows.add(new Object[] {passage(rs, 0), rs.getDouble("distance")});
                            }
                            return 0;
                        }).list();
                return new Answer(seen[0], rows);
            });
            if (answer.rows().size() >= limit) {
                return answer.rows();
            }
            if (candidates >= APPROXIMATE_CAP || answer.candidates() < candidates) {
                // The scan ended early: either the scope really has fewer matching rows than asked for, or the
                // iterative scan gave up (it does, with a selective condition on a partial index); only an exact
                // scan tells which.
                return null;
            }
            fetch = Math.min(APPROXIMATE_CAP, candidates * 4);
        }
    }

    /** Candidates the approximate search may ask the index for before the exact scan takes over. */
    static final int APPROXIMATE_CAP = 20_000;
    /** pgvector stops an iterative scan after this many tuples (default 20,000); a selective scope needs more. */
    static final int MAX_SCAN_TUPLES = 200_000;

    /** Most terms of a question that are used; a longer question is cut (the vector leg carries the rest). */
    static final int MAX_TERMS = 32;
    /** The matches of the chosen terms of an any-word search stay below this, whatever the order of the rows. */
    static final int ANY_WORD_CANDIDATES = 5000;

    /** The distinct words of a text (letters and digits, lower case), at most {@link #MAX_TERMS} of up to 64 characters. */
    static List<String> terms(String text) {
        List<String> words = new ArrayList<>();
        if (text == null) {
            return words;
        }
        for (String word : text.split("[^\\p{L}\\p{N}]+")) {
            String lower = word.toLowerCase(java.util.Locale.ROOT);
            if (lower.isEmpty() || lower.length() > 64 || words.contains(lower)) {
                continue;
            }
            words.add(lower);
            if (words.size() >= MAX_TERMS) {
                break;
            }
        }
        return words;
    }

    private List<Passage> textLeg(PassageScope scope, EmbeddingSpace space, String queryText, int limit,
            SearchOptions options) {
        List<String> terms = terms(queryText);
        if (terms.isEmpty()) {
            return List.of();
        }
        Resolved resolved = resolve(scope, space);
        if (resolved.books().isEmpty()) {
            return List.of();
        }
        int[] counts = resolved.chunks() <= SINGLE_PASS_CHUNKS
                ? singlePassCounts(resolved, options, terms) : matchCounts(resolved, options, terms);
        boolean everyTermMatches = java.util.Arrays.stream(counts).allMatch(c -> c > 0);
        List<Passage> hits = List.of();
        if (everyTermMatches) {
            hits = textQuery(resolved, options, "websearch_to_tsquery('simple', chunk_unaccent(:q_text))",
                    String.join(" ", terms), limit, java.util.Arrays.stream(counts).min().orElse(0) > TERM_COUNT_CAP
                            ? 20_000 : Integer.MAX_VALUE);
        }
        if (!hits.isEmpty()) {
            return hits;
        }
        // Not every word in one chunk: any word, the rarest first, until the matches would be too many to rank.
        List<Integer> order = new ArrayList<>();
        for (int i = 0; i < terms.size(); i++) {
            if (counts[i] > 0 && terms.get(i).codePointCount(0, terms.get(i).length()) >= 3) {
                order.add(i);
            }
        }
        order.sort(Comparator.comparingInt(i -> counts[i]));
        List<String> chosen = new ArrayList<>();
        long total = 0;
        for (int i : order) {
            if (!chosen.isEmpty() && total + counts[i] > ANY_WORD_CANDIDATES) {
                break;
            }
            chosen.add(terms.get(i));
            total += counts[i];
        }
        if (chosen.isEmpty()) {
            return List.of();
        }
        return textQuery(resolved, options, "to_tsquery('simple', chunk_unaccent(:q_text))",
                String.join(" | ", chosen), limit, Integer.MAX_VALUE);
    }

    /** Matches counted per term up to this many (inside the scope); more is "many". */
    static final int TERM_COUNT_CAP = 2000;

    /**
     * How many chunks of the scope contain each term, exactly, in one pass over the chunks of a small scope: one
     * statement and one scan instead of one index scan per term (a question of a dozen common words made a dozen
     * scans of thousands of rows each).
     */
    private int[] singlePassCounts(Resolved resolved, SearchOptions options, List<String> terms) {
        StringBuilder queries = new StringBuilder();
        StringBuilder counts = new StringBuilder();
        for (int i = 0; i < terms.size(); i++) {
            String sep = i > 0 ? ", " : "";
            queries.append(sep).append("to_tsquery('simple', chunk_unaccent(:t").append(i).append(")) AS q").append(i);
            counts.append(sep).append("count(*) FILTER (WHERE c.tsv @@ q.q").append(i).append(") AS n").append(i);
        }
        String sql = "WITH q AS (SELECT " + queries + ") SELECT " + counts + " FROM q, chunk c WHERE " + BOOKS
                + " AND c.section_kind IN (:q_kinds) AND " + resolved.extra();
        return transaction.execute(tx -> {
            var statement = jdbc.sql(sql).param("q_books", csv(resolved.books()))
                    .param("q_kinds", options.kinds().stream().map(Kind::name).toList());
            for (int i = 0; i < terms.size(); i++) {
                statement = statement.param("t" + i, terms.get(i));
            }
            if (resolved.params().containsKey("scope_start")) {
                statement = statement.param("scope_start", resolved.params().get("scope_start"))
                        .param("scope_end", resolved.params().get("scope_end"));
            }
            int[] result = new int[terms.size()];
            statement.query((rs, n) -> {
                for (int i = 0; i < result.length; i++) {
                    result[i] = rs.getInt("n" + i);
                }
                return 0;
            }).list();
            return result;
        });
    }

    /** How many chunks of the scope contain each term, counted up to {@link #TERM_COUNT_CAP} + 1. */
    private int[] matchCounts(Resolved resolved, SearchOptions options, List<String> terms) {
        StringBuilder sql = new StringBuilder("WITH scope_books AS MATERIALIZED (SELECT unnest(CAST(string_to_array("
                + ":q_books, ',') AS uuid[])) AS book_id) ");
        for (int i = 0; i < terms.size(); i++) {
            if (i > 0) {
                sql.append(" UNION ALL ");
            }
            sql.append("SELECT ").append(i).append(" AS i, count(*) AS n FROM (SELECT 1 FROM chunk c WHERE c.tsv @@"
                    + " to_tsquery('simple', chunk_unaccent(:t").append(i).append(")) AND c.book_id IN (SELECT book_id FROM scope_books)"
                    + " AND c.section_kind IN (:q_kinds) AND ").append(resolved.extra()).append(" LIMIT ")
                    .append(TERM_COUNT_CAP + 1).append(") m").append(i);
        }
        return transaction.execute(tx -> {
            var statement = jdbc.sql(sql.toString()).param("q_books", csv(resolved.books()))
                    .param("q_kinds", options.kinds().stream().map(Kind::name).toList());
            for (int i = 0; i < terms.size(); i++) {
                statement = statement.param("t" + i, terms.get(i));
            }
            if (resolved.params().containsKey("scope_start")) {
                statement = statement.param("scope_start", resolved.params().get("scope_start"))
                        .param("scope_end", resolved.params().get("scope_end"));
            }
            int[] counts = new int[terms.size()];
            statement.query((rs, n) -> {
                counts[rs.getInt("i")] = rs.getInt("n");
                return 0;
            }).list();
            return counts;
        });
    }

    /** Ranks the matches of a tsquery inside the scope; {@code candidates} bounds how many rows are ranked. */
    private List<Passage> textQuery(Resolved resolved, SearchOptions options, String tsquery, String text, int limit,
            int candidates) {
        String sql = "SELECT * FROM (SELECT " + COLUMNS.replace("cs.text_generation", "c.text_generation") + ", ts_rank_cd(c.tsv, q.query, 32) AS rank FROM"
                + " (SELECT " + tsquery + " AS query) q CROSS JOIN LATERAL (SELECT c0.*, cs0.text_generation FROM chunk c0"
                + " JOIN chunk_set cs0 ON cs0.book_id = c0.book_id"
                + " WHERE c0.tsv @@ q.query AND c0.book_id = ANY (SELECT unnest(CAST(string_to_array(:q_books, ',') AS uuid[])))"
                + " AND c0.section_kind IN (:q_kinds) AND "
                + resolved.extra().replace("c.", "c0.") + " LIMIT " + candidates + ") c) ranked"
                + " ORDER BY rank DESC, book_id, ordinal LIMIT " + limit;
        return transaction.execute(tx -> {
            var statement = jdbc.sql(sql).param("q_text", text).param("q_books", csv(resolved.books()))
                    .param("q_kinds", options.kinds().stream().map(Kind::name).toList());
            if (resolved.params().containsKey("scope_start")) {
                statement = statement.param("scope_start", resolved.params().get("scope_start"))
                        .param("scope_end", resolved.params().get("scope_end"));
            }
            List<Passage> rows = statement.query((rs, n) -> passage(rs, rs.getDouble("rank"))).list();
            List<Passage> ranked = new ArrayList<>();
            for (int i = 0; i < rows.size(); i++) {
                ranked.add(withScore(rows.get(i), rows.get(i).score(), null, i + 1));
            }
            return ranked;
        });
    }

    // ----- space, mapping

    private EmbeddingSpace space(SearchOptions options) {
        if (options.spaceKey() == null) {
            return spaces.active();
        }
        return spaces.find(options.spaceKey()).orElseThrow(
                () -> new IllegalArgumentException("There is no embedding space " + options.spaceKey()));
    }

    private float[] embedQuery(EmbeddingSpace space, String text) {
        EmbeddingGateway.Result result = embeddings.embed(new EmbeddingGateway.Call(space.vendor(), space.model(),
                List.of(text), EmbeddingGateway.Purpose.QUERY, CallContext.of("SEARCH_QUERY")));
        return result.vectors().get(0);
    }

    private static Passage passage(java.sql.ResultSet rs, double score) throws java.sql.SQLException {
        return new Passage(rs.getObject("id", UUID.class), rs.getObject("book_id", UUID.class),
                rs.getObject("section_id", UUID.class), Kind.valueOf(rs.getString("section_kind")),
                rs.getString("section_title"), rs.getString("heading_path"), rs.getString("text"),
                rs.getLong("char_start"), rs.getLong("core_start"), rs.getLong("char_end"), rs.getInt("page_start"),
                rs.getInt("page_end"), rs.getString("label_start"), rs.getString("label_end"), rs.getInt("ordinal"),
                score, null, null, rs.getLong("text_generation"));
    }

    private static Passage withScore(Passage p, double score, Integer vectorRank, Integer textRank) {
        return new Passage(p.chunkId(), p.bookId(), p.sectionId(), p.sectionKind(), p.sectionTitle(), p.headingPath(),
                p.text(), p.charStart(), p.coreStart(), p.charEnd(), p.pageStart(), p.pageEnd(), p.labelStart(),
                p.labelEnd(), p.ordinal(), score, vectorRank, textRank, p.textGeneration());
    }

    static String literal(float[] vector) {
        StringBuilder text = new StringBuilder(vector.length * 10 + 2).append('[');
        for (int i = 0; i < vector.length; i++) {
            if (i > 0) {
                text.append(',');
            }
            text.append(vector[i]);
        }
        return text.append(']').toString();
    }
}
