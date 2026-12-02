package com.personallibrary.retrieval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import com.personallibrary.AbstractIntegrationTest;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * The hybrid search is the candidate pool: the best 40 of the vector leg and the best 20 of the full-text leg, each once, by
 * cosine similarity to the query. The test holds its own reference of that definition (exact cosine over every chunk, the
 * full-text leg as the search reports it) and compares: the same passages in the same order, the similarity of a passage
 * only the full-text leg found read from the database, and exact-term passages of short queries in the pool.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class UnionPoolIT extends AbstractIntegrationTest {

    private static final float[] QUERY = {1, 0, 0, 0};

    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    PassageSearch search;

    String space = "test/union-" + System.nanoTime();
    String word = "quokka" + System.nanoTime();
    UUID book;
    /** Chunks whose text holds {@code word}; vectors far from the query, so the vector leg's 40 do not reach them. */
    List<UUID> keyword = new ArrayList<>();
    Map<UUID, double[]> vectors = new java.util.HashMap<>();

    @BeforeAll
    void seed() {
        int id = SeededPassages.space(jdbc, space, 4);
        book = SeededPassages.book(jdbc);
        for (int i = 0; i < 90; i++) {
            double[] v = {1, 0.01 * i, 0.002 * (i % 7), 0};
            UUID chunk = SeededPassages.chunk(jdbc, book, i, "CHAPTER", "Ordinary passage number " + i, id, text(v));
            vectors.put(chunk, v);
        }
        for (int i = 0; i < 25; i++) { // more than the 20 of the full-text leg
            double[] v = {0.05 * (i % 5), 0, 1, 0.1 * (i % 3)};
            UUID chunk = SeededPassages.chunk(jdbc, book, 100 + i, "CHAPTER", "The " + word + " number " + i, id, text(v));
            keyword.add(chunk);
            vectors.put(chunk, v);
        }
        SeededPassages.state(jdbc, book, id, 7, true);
    }

    private static String text(double[] v) {
        return java.util.Arrays.toString(v).replace(" ", "");
    }

    private SearchOptions options() {
        return new SearchOptions(space, 60, 60, null); // a pool of 60: 40 of the vector leg, 20 of the full-text leg
    }

    private static double cosine(double[] a, float[] b) {
        double dot = 0;
        double na = 0;
        double nb = 0;
        for (int i = 0; i < a.length; i++) {
            dot += a[i] * b[i];
            na += a[i] * a[i];
            nb += b[i] * b[i];
        }
        return dot / Math.sqrt(na * nb);
    }

    @Test
    void thePoolIsTheVectorLegsBest40AndTheFullTextLegsBest20ByTheirOwnSimilarity() {
        List<Passage> pool = search.hybrid(PassageScope.library(), word, QUERY, options());

        // the reference: every chunk by exact cosine, the 40 best; the 20 best of the full-text leg
        List<UUID> byCosine = vectors.keySet().stream()
                .sorted(Comparator.comparingDouble((UUID c) -> cosine(vectors.get(c), QUERY)).reversed()).toList();
        Set<UUID> expected = new LinkedHashSet<>(byCosine.subList(0, 40));
        List<UUID> textLeg = search.fullText(PassageScope.library(), word, options().withLimit(20)).stream().map(Passage::chunkId).toList();
        assertThat(textLeg).hasSize(20).isSubsetOf(keyword);
        expected.addAll(textLeg);

        assertThat(pool).hasSize(60).extracting(Passage::chunkId).containsExactlyInAnyOrderElementsOf(expected);
        assertThat(pool).extracting(Passage::score).isSortedAccordingTo(Comparator.reverseOrder());
        for (Passage p : pool) {
            assertThat(p.score()).as("cosine of " + p.chunkId()).isCloseTo(cosine(vectors.get(p.chunkId()), QUERY), within(1e-5));
        }
        assertThat(pool).filteredOn(p -> p.vectorRank() == null).hasSize(20).allSatisfy(p -> assertThat(p.textRank()).isBetween(1, 20));
        assertThat(pool).filteredOn(p -> p.vectorRank() != null).hasSize(40);
    }

    @Test
    void theSimilarityOfPassagesIsReadInOneStatementByChunkId() {
        Map<UUID, Double> found = search.similarities(QUERY, options(), keyword.subList(0, 5));

        assertThat(found).hasSize(5);
        found.forEach((id, s) -> assertThat(s).isCloseTo(cosine(vectors.get(id), QUERY), within(1e-5)));
        assertThat(search.similarities(QUERY, options(), List.of())).isEmpty();
        assertThat(search.similarities(QUERY, options(), List.of(UUID.randomUUID()))).isEmpty();
    }

    @Test
    void shortKeywordQueriesStillFindTheExactTermPassages() {
        // one to four terms: the full-text leg's passages are in the pool although their meaning is far from the query vector
        for (String query : List.of(word, word + " number", word + " number 3", "The " + word + " number 3")) {
            List<Passage> pool = search.hybrid(PassageScope.library(), query, QUERY, options());
            assertThat(pool).as(query).extracting(Passage::chunkId).containsAnyElementsOf(keyword);
            assertThat(pool.stream().filter(p -> p.textRank() != null)).as(query).isNotEmpty();
        }
        List<Passage> exact = search.hybrid(PassageScope.library(), word + " number 3", QUERY, options());
        assertThat(exact).filteredOn(p -> p.textRank() != null && p.textRank() == 1).extracting(Passage::text)
                .containsExactly("The " + word + " number 3");
    }

    @Test
    void aQueryWithoutWordsIsTheVectorLegAlone() {
        List<Passage> pool = search.hybrid(PassageScope.library(), "  ", QUERY, options());

        assertThat(pool).hasSize(40).allSatisfy(p -> assertThat(p.textRank()).isNull());
    }

    @Test
    void theLimitCutsThePoolAndKeepsItsOrder() {
        List<Passage> all = search.hybrid(PassageScope.library(), word, QUERY, options());
        List<Passage> few = search.hybrid(PassageScope.library(), word, QUERY, options().withLimit(7));

        assertThat(few).extracting(Passage::chunkId).containsExactlyElementsOf(all.stream().limit(7).map(Passage::chunkId).toList());
    }
}
