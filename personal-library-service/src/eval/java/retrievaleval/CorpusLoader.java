package retrievaleval;

import java.sql.Array;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.personallibrary.processing.EmbeddingSpace;
import com.personallibrary.retrieval.RetrievalSettings;

import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Reads the library: chunks, sections' summaries, books and the vectors of the active space. Read-only; every statement
 * is a SELECT on the owner's tables.
 */
final class CorpusLoader {

    private final JdbcClient jdbc;

    CorpusLoader(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    Corpus load(EmbeddingSpace space) {
        List<String> kinds = RetrievalSettings.defaults().kinds().stream().map(Enum::name).toList();
        record Row(UUID id, UUID book, String title, int ordinal, UUID section, String kind, String path, String text,
                long generation) {
        }
        List<Row> rows = jdbc.sql("""
                SELECT c.id, c.book_id, b.title, c.ordinal, c.section_id, c.section_kind, c.heading_path, c.text,
                       cs.text_generation
                FROM chunk c
                JOIN chunk_set cs ON cs.book_id = c.book_id
                JOIN book_embedding_state st ON st.book_id = cs.book_id AND st.space_id = :space AND st.ready_at IS NOT NULL
                JOIN book b ON b.id = c.book_id
                WHERE c.section_kind IN (:kinds)
                ORDER BY b.title, c.book_id, c.ordinal""")
                .param("space", space.id()).param("kinds", kinds)
                .query((rs, n) -> new Row(rs.getObject("id", UUID.class), rs.getObject("book_id", UUID.class),
                        rs.getString("title"), rs.getInt("ordinal"), rs.getObject("section_id", UUID.class),
                        rs.getString("section_kind"), rs.getString("heading_path"), rs.getString("text"),
                        rs.getLong("text_generation")))
                .list();
        Map<UUID, Integer> lastOrdinal = new HashMap<>();
        rows.forEach(r -> lastOrdinal.merge(r.book(), r.ordinal(), Math::max));
        Map<String, String> summaries = new HashMap<>();
        jdbc.sql("""
                SELECT s.book_id, s.section_id, s.text_generation, s.summary FROM section_summary s
                WHERE s.section_id IS NOT NULL AND s.level IN ('LEAF', 'CHAPTER')""")
                .query((rs, n) -> {
                    summaries.put(rs.getObject("book_id", UUID.class) + "|" + rs.getObject("section_id", UUID.class) + "|"
                            + rs.getLong("text_generation"), rs.getString("summary"));
                    return 0;
                }).list();
        List<Corpus.Passage> passages = new ArrayList<>();
        for (Row r : rows) {
            int last = Math.max(1, lastOrdinal.get(r.book()));
            passages.add(new Corpus.Passage(r.id(), r.book(), r.title(), r.ordinal(), r.section(), r.kind(), r.path(),
                    r.text(), r.ordinal() / (double) last,
                    summaries.get(r.book() + "|" + r.section() + "|" + r.generation())));
        }
        Map<UUID, float[]> vectors = new HashMap<>();
        jdbc.sql("""
                SELECT ce.chunk_id, ce.embedding::real[] AS v FROM chunk_embedding ce
                WHERE ce.space_id = :space AND ce.chunk_id IN (SELECT c.id FROM chunk c WHERE c.section_kind IN (:kinds))""")
                .param("space", space.id()).param("kinds", kinds)
                .query((rs, n) -> {
                    Array array = rs.getArray("v");
                    Object[] boxed = (Object[]) array.getArray();
                    float[] v = new float[boxed.length];
                    for (int i = 0; i < v.length; i++) {
                        v[i] = ((Number) boxed[i]).floatValue();
                    }
                    vectors.put(rs.getObject("chunk_id", UUID.class), v);
                    return 0;
                }).list();
        List<Corpus.Passage> withVectors = passages.stream().filter(p -> vectors.containsKey(p.id())).toList();
        return new Corpus(space.key(), space.vendor(), space.model(), space.dimensions(), withVectors, vectors);
    }
}
