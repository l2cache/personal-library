package retrievaleval;

import java.sql.Array;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Set;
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

    /**
     * Which books are read: all, the listed ones, or whole books chosen by a seeded shuffle until the next would take the
     * total past {@code maxPassages} (a library cannot be cut inside a book: B0 is restricted by production's book scope).
     */
    record Selection(List<UUID> books, int maxPassages, long seed) {
        static final Selection ALL = new Selection(List.of(), 0, 0);

        boolean restricts() {
            return !books.isEmpty() || maxPassages > 0;
        }
    }

    Corpus load(EmbeddingSpace space) {
        return load(space, Selection.ALL);
    }

    Corpus load(EmbeddingSpace space, Selection selection) {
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
        String restriction = "";
        List<UUID> chosen = null;
        if (selection.restricts()) {
            Map<UUID, Integer> sizes = new java.util.LinkedHashMap<>();
            rows.forEach(r -> sizes.merge(r.book(), 1, Integer::sum));
            List<UUID> candidates = new ArrayList<>(sizes.keySet());
            if (!selection.books().isEmpty()) {
                List<UUID> unknown = selection.books().stream().filter(b -> !sizes.containsKey(b)).toList();
                if (!unknown.isEmpty()) {
                    throw new IllegalArgumentException("Books without retrievable passages in the active space " + space.key() + ": " + unknown);
                }
                candidates = new ArrayList<>(selection.books());
                restriction = "--books: " + candidates.size() + " book(s)";
            }
            if (selection.maxPassages() > 0) {
                candidates.sort(java.util.Comparator.comparing(UUID::toString));
                java.util.Collections.shuffle(candidates, new java.util.Random(selection.seed() ^ 0x5C09EL));
                List<UUID> fit = new ArrayList<>();
                int total = 0;
                for (UUID book : candidates) {
                    if (total + sizes.get(book) <= selection.maxPassages()) {
                        fit.add(book);
                        total += sizes.get(book);
                    }
                }
                if (fit.isEmpty()) {
                    UUID smallest = candidates.stream().min(java.util.Comparator.comparingInt(sizes::get)).orElseThrow();
                    fit.add(smallest);
                    restriction += (restriction.isEmpty() ? "" : "; ") + "--max-passages " + selection.maxPassages()
                            + ": no whole book fits, the smallest book (" + sizes.get(smallest) + " passages) is used";
                } else {
                    restriction += (restriction.isEmpty() ? "" : "; ") + "--max-passages " + selection.maxPassages() + ": "
                            + fit.size() + " whole book(s), " + total + " passages";
                }
                candidates = fit;
            }
            chosen = candidates;
            Set<UUID> keep = new HashSet<>(chosen);
            rows = rows.stream().filter(r -> keep.contains(r.book())).toList();
        }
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
                WHERE ce.space_id = :space AND ce.book_id IN (:books)
                  AND ce.chunk_id IN (SELECT c.id FROM chunk c WHERE c.section_kind IN (:kinds))""")
                .param("space", space.id()).param("kinds", kinds)
                .param("books", rows.stream().map(Row::book).distinct().toList())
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
        Corpus corpus = new Corpus(space.key(), space.vendor(), space.model(), space.dimensions(), withVectors, vectors);
        if (chosen != null) {
            Set<UUID> present = new java.util.LinkedHashSet<>(corpus.books());
            corpus.restrictedBooks = chosen.stream().filter(present::contains).toList();
            corpus.restriction = restriction;
        }
        return corpus;
    }
}
