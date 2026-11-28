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
 * <p>The vector leg orders by {@code embedding::vector(N) <=> query} with the space id written into the statement as a
 * literal, which is what the space's partial HNSW index matches ({@link EmbeddingSpaces}); with
 * {@code hnsw.iterative_scan = relaxed_order} the index keeps scanning until the filters (scope, kind, readiness)
 * leave enough rows, and the result is sorted by distance afterwards because that mode may deliver slightly out of
 * order.
 */
@Service
class JdbcPassageSearch implements PassageSearch {

    /** Reciprocal rank fusion constant. */
    static final int RRF_K = 60;

    private static final String COLUMNS = """
            c.id, c.book_id, c.section_id, c.section_kind, c.section_title, c.heading_path, c.text, c.char_start,
            c.core_start, c.char_end, c.page_start, c.page_end, c.label_start, c.label_end, c.ordinal""";

    private final JdbcClient jdbc;
    private final EmbeddingSpaces spaces;
    private final EmbeddingGateway embeddings;
    private final TransactionTemplate transaction;

    JdbcPassageSearch(JdbcClient jdbc, EmbeddingSpaces spaces, EmbeddingGateway embeddings,
            PlatformTransactionManager transactionManager) {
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

    private List<Passage> hybrid(PassageScope scope, EmbeddingSpace space, String queryText, float[] vector,
            SearchOptions options) {
        List<Passage> vectorHits = vectorLeg(scope, space, vector, options.candidates(), options);
        List<Passage> textHits = queryText == null || queryText.isBlank() ? List.of()
                : textLeg(scope, space, queryText, options.candidates(), options);
        return fuse(vectorHits, textHits, options.limit());
    }

    /** Reciprocal rank fusion of two ranked lists: {@code sum of 1 / (k + rank)}; a passage in both legs wins. */
    static List<Passage> fuse(List<Passage> vectorHits, List<Passage> textHits, int limit) {
        Map<UUID, Passage> byChunk = new LinkedHashMap<>();
        Map<UUID, Double> score = new LinkedHashMap<>();
        Map<UUID, Integer> vectorRank = new LinkedHashMap<>();
        Map<UUID, Integer> textRank = new LinkedHashMap<>();
        for (int i = 0; i < vectorHits.size(); i++) {
            Passage p = vectorHits.get(i);
            byChunk.putIfAbsent(p.chunkId(), p);
            score.merge(p.chunkId(), 1.0 / (RRF_K + i + 1), Double::sum);
            vectorRank.put(p.chunkId(), i + 1);
        }
        for (int i = 0; i < textHits.size(); i++) {
            Passage p = textHits.get(i);
            byChunk.putIfAbsent(p.chunkId(), p);
            score.merge(p.chunkId(), 1.0 / (RRF_K + i + 1), Double::sum);
            textRank.put(p.chunkId(), i + 1);
        }
        List<Passage> fused = new ArrayList<>();
        for (Map.Entry<UUID, Passage> e : byChunk.entrySet()) {
            Passage p = e.getValue();
            fused.add(new Passage(p.chunkId(), p.bookId(), p.sectionId(), p.sectionKind(), p.sectionTitle(),
                    p.headingPath(), p.text(), p.charStart(), p.coreStart(), p.charEnd(), p.pageStart(), p.pageEnd(),
                    p.labelStart(), p.labelEnd(), p.ordinal(), score.get(e.getKey()), vectorRank.get(e.getKey()),
                    textRank.get(e.getKey())));
        }
        fused.sort(Comparator.comparingDouble(Passage::score).reversed());
        return fused.size() > limit ? List.copyOf(fused.subList(0, limit)) : List.copyOf(fused);
    }

    // ----- legs

    /** Scopes with at most this many chunks are searched exactly (every vector compared); larger ones use HNSW. */
    static final long EXACT_LIMIT = 60_000;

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
                params.put("scope_books", books.bookIds());
                yield "cs.book_id IN (:scope_books)";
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
        String column = "(ce.embedding::vector(" + space.dimensions() + "))";
        String distance = column + " <=> CAST(:q_vector AS vector(" + space.dimensions() + "))";
        String sql;
        if (resolved.chunks() <= EXACT_LIMIT || scope instanceof PassageScope.Span) {
            // Small scope: compare every vector of it. "+ 0" keeps the planner from using the HNSW index here,
            // whose scan would not see the scope condition of the join and would return too few rows.
            sql = "SELECT " + COLUMNS + ", " + distance + " AS distance FROM chunk c JOIN chunk_embedding ce"
                    + " ON ce.chunk_id = c.id AND ce.space_id = " + space.id() + " WHERE c.book_id IN (:q_books)"
                    + " AND c.section_kind IN (:q_kinds) AND " + resolved.extra() + " ORDER BY (" + distance
                    + ") + 0 LIMIT " + limit;
        } else {
            // Large scope: HNSW with the scope as a condition on the index scan itself (ce.book_id), which the
            // iterative scan can follow; kinds are checked on the candidates, which are over-fetched for that.
            sql = "SELECT " + COLUMNS + ", k.distance FROM (SELECT ce.chunk_id, " + distance
                    + " AS distance FROM chunk_embedding ce WHERE ce.space_id = " + space.id()
                    + " AND ce.book_id IN (:q_books) ORDER BY " + distance + " LIMIT " + (limit * 3 + 20) + ") k"
                    + " JOIN chunk c ON c.id = k.chunk_id WHERE c.section_kind IN (:q_kinds) ORDER BY k.distance"
                    + " LIMIT " + limit;
        }
        List<Object[]> rows = transaction.execute(tx -> {
            jdbc.sql("""
                    SELECT set_config('hnsw.iterative_scan', 'relaxed_order', true),
                           set_config('hnsw.ef_search', '100', true),
                           set_config('hnsw.max_scan_tuples', '40000', true)""").query((rs, n) -> 0).list();
            var statement = jdbc.sql(sql).param("q_vector", literal(vector)).param("q_books", resolved.books())
                    .param("q_kinds", options.kinds().stream().map(Kind::name).toList());
            if (scope instanceof PassageScope.Span) {
                statement = statement.param("scope_start", resolved.params().get("scope_start"))
                        .param("scope_end", resolved.params().get("scope_end"));
            }
            return statement.query((rs, n) -> new Object[] {passage(rs, 0), rs.getDouble("distance")}).list();
        });
        List<Object[]> sorted = new ArrayList<>(rows);
        sorted.sort(Comparator.comparingDouble(r -> (Double) r[1]));
        List<Passage> result = new ArrayList<>();
        for (int i = 0; i < sorted.size(); i++) {
            result.add(withScore((Passage) sorted.get(i)[0], 1 - (Double) sorted.get(i)[1], i + 1, null));
        }
        return result;
    }

    /** Most matches that are ranked when the query had to fall back to "any word": ranking all would be slow. */
    static final int ANY_WORD_CANDIDATES = 5000;

    private List<Passage> textLeg(PassageScope scope, EmbeddingSpace space, String queryText, int limit,
            SearchOptions options) {
        if (queryText == null || queryText.isBlank()) {
            return List.of();
        }
        Resolved resolved = resolve(scope, space);
        if (resolved.books().isEmpty()) {
            return List.of();
        }
        List<Passage> hits = textQuery(resolved, options, "websearch_to_tsquery('simple', chunk_unaccent(:q_text))",
                queryText, limit, Integer.MAX_VALUE);
        if (hits.isEmpty()) {
            // websearch_to_tsquery wants every word; a question rarely has them all in one chunk: any word then
            String anyWord = anyWord(queryText);
            if (!anyWord.isEmpty()) {
                hits = textQuery(resolved, options, "to_tsquery('simple', chunk_unaccent(:q_text))", anyWord, limit,
                        ANY_WORD_CANDIDATES);
            }
        }
        return hits;
    }

    private List<Passage> textQuery(Resolved resolved, SearchOptions options, String tsquery, String text, int limit,
            int candidates) {
        String sql = "SELECT * FROM (SELECT " + COLUMNS + ", ts_rank_cd(c.tsv, q.query, 32) AS rank FROM"
                + " (SELECT " + tsquery + " AS query) q CROSS JOIN LATERAL (SELECT * FROM chunk c0"
                + " WHERE c0.tsv @@ q.query AND c0.book_id IN (:q_books) AND c0.section_kind IN (:q_kinds) LIMIT "
                + candidates + ") c WHERE " + resolved.extra() + ") ranked ORDER BY rank DESC, book_id, ordinal LIMIT "
                + limit;
        return transaction.execute(tx -> {
            var statement = jdbc.sql(sql).param("q_text", text).param("q_books", resolved.books())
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

    /** The words of a text joined with OR for {@code to_tsquery}: letters and digits only, at least three of them. */
    static String anyWord(String text) {
        List<String> words = new ArrayList<>();
        for (String word : text.split("[^\\p{L}\\p{N}]+")) {
            String lower = word.toLowerCase(java.util.Locale.ROOT);
            if (lower.codePointCount(0, lower.length()) >= 3 && !words.contains(lower)) {
                words.add(lower);
            }
        }
        return String.join(" | ", words);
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
                score, null, null);
    }

    private static Passage withScore(Passage p, double score, Integer vectorRank, Integer textRank) {
        return new Passage(p.chunkId(), p.bookId(), p.sectionId(), p.sectionKind(), p.sectionTitle(), p.headingPath(),
                p.text(), p.charStart(), p.coreStart(), p.charEnd(), p.pageStart(), p.pageEnd(), p.labelStart(),
                p.labelEnd(), p.ordinal(), score, vectorRank, textRank);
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
