package retrievaleval;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The tables of the evaluation ({@code eval_doc}, {@code eval_variant}) and the legs that read them: the same exact
 * cosine scan and the same full-text query logic as production's passage search ({@code JdbcPassageSearch}), over the text
 * and vectors of a variant instead of the chunk table. The only tables this harness creates or writes; the owner's
 * tables are only read.
 */
final class EvalIndex {

    /** A row of a variant's index. {@code embedding} and {@code body} may be null (a leg that does not use them). */
    record Doc(String docId, UUID chunkId, UUID bookId, int ordinal, String body, float[] embedding) {
    }

    /** production's limits of the any-word fallback ({@code JdbcPassageSearch}). */
    static final int MAX_TERMS = 32;
    static final int ANY_WORD_CANDIDATES = 5000;

    private final JdbcClient jdbc;

    EvalIndex(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    void ensureSchema() {
        jdbc.sql("""
                CREATE TABLE IF NOT EXISTS eval_doc (
                    variant   text    NOT NULL,
                    doc_id    text    NOT NULL,
                    chunk_id  uuid    NOT NULL,
                    book_id   uuid    NOT NULL,
                    ordinal   integer NOT NULL,
                    body      text,
                    tsv       tsvector,
                    embedding vector,
                    PRIMARY KEY (variant, doc_id)
                )""").update();
        jdbc.sql("CREATE TABLE IF NOT EXISTS eval_variant (variant text PRIMARY KEY, fingerprint text NOT NULL, "
                + "built_at timestamptz NOT NULL DEFAULT now())").update();
        jdbc.sql("CREATE INDEX IF NOT EXISTS eval_doc_tsv_idx ON eval_doc USING gin (tsv)").update();
    }

    /** Replaces a variant's rows when its fingerprint changed; returns true when rows were written. */
    boolean load(String variant, String fingerprint, List<Doc> docs) {
        String known = jdbc.sql("SELECT fingerprint FROM eval_variant WHERE variant = :v").param("v", variant)
                .query(String.class).optional().orElse(null);
        if (fingerprint.equals(known)) {
            return false;
        }
        jdbc.sql("DELETE FROM eval_doc WHERE variant = :v").param("v", variant).update();
        for (Doc d : docs) {
            jdbc.sql("""
                    INSERT INTO eval_doc (variant, doc_id, chunk_id, book_id, ordinal, body, tsv, embedding)
                    VALUES (:variant, :doc, :chunk, :book, :ordinal, :body,
                            CASE WHEN CAST(:body AS text) IS NULL THEN NULL ELSE to_tsvector('simple', chunk_unaccent(CAST(:body AS text))) END,
                            CASE WHEN CAST(:vector AS text) IS NULL THEN NULL ELSE CAST(CAST(:vector AS text) AS vector) END)""")
                    .param("variant", variant).param("doc", d.docId()).param("chunk", d.chunkId())
                    .param("book", d.bookId()).param("ordinal", d.ordinal()).param("body", d.body())
                    .param("vector", d.embedding() == null ? null : literal(d.embedding())).update();
        }
        jdbc.sql("""
                INSERT INTO eval_variant (variant, fingerprint) VALUES (:v, :f)
                ON CONFLICT (variant) DO UPDATE SET fingerprint = EXCLUDED.fingerprint, built_at = now()""")
                .param("v", variant).param("f", fingerprint).update();
        return true;
    }

    /** Exact cosine scan: {@code limit} nearest docs of the variant, score = cosine similarity. */
    List<Fusion.Ranked> vectorLeg(String variant, float[] query, int limit) {
        return jdbc.sql("""
                SELECT chunk_id, 1 - (embedding <=> CAST(:q AS vector)) AS score FROM eval_doc
                WHERE variant = :v AND embedding IS NOT NULL
                ORDER BY embedding <=> CAST(:q AS vector), book_id, ordinal LIMIT :n""")
                .param("q", literal(query)).param("v", variant).param("n", limit)
                .query((rs, i) -> new Fusion.Ranked(rs.getObject("chunk_id", UUID.class), rs.getDouble("score"))).list();
    }

    /** The nearest question rows (variant of generated questions), each with its passage. */
    List<Fusion.QuestionHit> questionHits(String variant, float[] query, int limit) {
        return jdbc.sql("""
                SELECT chunk_id, doc_id, 1 - (embedding <=> CAST(:q AS vector)) AS score FROM eval_doc
                WHERE variant = :v AND embedding IS NOT NULL
                ORDER BY embedding <=> CAST(:q AS vector), doc_id LIMIT :n""")
                .param("q", literal(query)).param("v", variant).param("n", limit)
                .query((rs, i) -> new Fusion.QuestionHit(rs.getObject("chunk_id", UUID.class), rs.getString("doc_id"),
                        rs.getDouble("score"))).list();
    }

    /** The distinct words of a text as production's full-text leg cuts them (lower case, at most 32). */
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

    /**
     * Full-text leg with production's logic: every word in one doc when every word occurs somewhere (websearch query),
     * otherwise any word, the rarest first, ranked by {@code ts_rank_cd(..., 32)}, ties by book and ordinal.
     */
    List<Fusion.Ranked> textLeg(String variant, String queryText, int limit) {
        List<String> terms = terms(queryText);
        if (terms.isEmpty()) {
            return List.of();
        }
        StringBuilder queries = new StringBuilder();
        StringBuilder counts = new StringBuilder();
        for (int i = 0; i < terms.size(); i++) {
            String sep = i > 0 ? ", " : "";
            queries.append(sep).append("to_tsquery('simple', chunk_unaccent(:t").append(i).append(")) AS q").append(i);
            counts.append(sep).append("count(*) FILTER (WHERE d.tsv @@ q.q").append(i).append(") AS n").append(i);
        }
        var statement = jdbc.sql("WITH q AS (SELECT " + queries + ") SELECT " + counts
                + " FROM q, eval_doc d WHERE d.variant = :v AND d.tsv IS NOT NULL").param("v", variant);
        for (int i = 0; i < terms.size(); i++) {
            statement = statement.param("t" + i, terms.get(i));
        }
        int[] counted = statement.query((rs, n) -> {
            int[] c = new int[terms.size()];
            for (int i = 0; i < c.length; i++) {
                c[i] = rs.getInt("n" + i);
            }
            return c;
        }).single();
        if (Arrays.stream(counted).allMatch(c -> c > 0)) {
            List<Fusion.Ranked> hits = ranked(variant, "websearch_to_tsquery('simple', chunk_unaccent(:text))",
                    String.join(" ", terms), limit);
            if (!hits.isEmpty()) {
                return hits;
            }
        }
        List<Integer> order = new ArrayList<>();
        for (int i = 0; i < terms.size(); i++) {
            if (counted[i] > 0 && terms.get(i).codePointCount(0, terms.get(i).length()) >= 3) {
                order.add(i);
            }
        }
        order.sort(Comparator.comparingInt(i -> counted[i]));
        List<String> chosen = new ArrayList<>();
        long total = 0;
        for (int i : order) {
            if (!chosen.isEmpty() && total + counted[i] > ANY_WORD_CANDIDATES) {
                break;
            }
            chosen.add(terms.get(i));
            total += counted[i];
        }
        if (chosen.isEmpty()) {
            return List.of();
        }
        return ranked(variant, "to_tsquery('simple', chunk_unaccent(:text))", String.join(" | ", chosen), limit);
    }

    private List<Fusion.Ranked> ranked(String variant, String tsquery, String text, int limit) {
        return jdbc.sql("SELECT chunk_id, ts_rank_cd(tsv, q.query, 32) AS score FROM (SELECT " + tsquery
                + " AS query) q, eval_doc d WHERE d.variant = :v AND d.tsv @@ q.query"
                + " ORDER BY score DESC, d.book_id, d.ordinal LIMIT :n")
                .param("text", text).param("v", variant).param("n", limit)
                .query((rs, i) -> new Fusion.Ranked(rs.getObject("chunk_id", UUID.class), rs.getDouble("score"))).list();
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
