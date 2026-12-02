package com.personallibrary.retrieval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.personallibrary.AbstractIntegrationTest;
import com.personallibrary.organization.CollectionMembership;
import com.personallibrary.processing.SectionTree.Kind;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

/** Scope filtering and ordering of the passage search on seeded data (a 4-dimensional space of the test's own). */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PassageSearchIT extends AbstractIntegrationTest {

    private static final float[] TOWARDS_A = {1, 0, 0, 0};

    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    PassageSearch search;

    String space = "test/search-" + System.nanoTime();
    UUID bookA;
    UUID bookB;
    UUID bookC;
    UUID notReady;
    UUID bibliography;
    UUID cafeChunk;
    UUID bothLegs;

    @BeforeAll
    void seed() {
        int id = SeededPassages.space(jdbc, space, 4);
        bookA = SeededPassages.book(jdbc);
        bookB = SeededPassages.book(jdbc);
        bookC = SeededPassages.book(jdbc);
        notReady = SeededPassages.book(jdbc);
        for (int i = 0; i < 10; i++) {
            SeededPassages.chunk(jdbc, bookA, i, "CHAPTER", "Alpha passage number " + i, id,
                    "[1," + (i * 0.05) + ",0,0]");
            SeededPassages.chunk(jdbc, bookB, i, "CHAPTER", "Beta passage number " + i, id,
                    "[0.9," + (i * 0.05 + 0.2) + ",0,0]");
            SeededPassages.chunk(jdbc, bookC, i, "SECTION", "Gamma passage number " + i, id, "[1,0.1,0,0]");
        }
        cafeChunk = SeededPassages.chunk(jdbc, bookB, 10, "CHAPTER", "A visit to the Café de Flore", id,
                "[0,0,1,0]");
        bothLegs = SeededPassages.chunk(jdbc, bookA, 10, "CHAPTER", "The zebra crossing", id, "[0,0,0,1]");
        bibliography = SeededPassages.chunk(jdbc, bookA, 11, "BIBLIOGRAPHY", "Zebras, A. (1990). Zebras.", id,
                "[1,0,0,0]");
        SeededPassages.chunk(jdbc, notReady, 0, "CHAPTER", "Alpha passage not ready", id, "[1,0,0,0]");
        SeededPassages.state(jdbc, bookA, id, 7, true);
        SeededPassages.state(jdbc, bookB, id, 7, true);
        SeededPassages.state(jdbc, bookC, id, 7, true);
        SeededPassages.state(jdbc, notReady, id, 7, false);
    }

    private SearchOptions options(int limit) {
        return SearchOptions.of(limit).inSpace(space);
    }

    @Test
    void vectorSearchStaysInTheScopeAndIsOrderedByScore() {
        List<Passage> found = search.vector(PassageScope.books(List.of(bookA, bookB)), TOWARDS_A, options(15));

        assertThat(found).isNotEmpty().extracting(Passage::bookId).containsOnly(bookA, bookB);
        assertThat(found).extracting(Passage::score).isSortedAccordingTo(Comparator.reverseOrder());
        assertThat(found.get(0).bookId()).isEqualTo(bookA);
        assertThat(found).extracting(Passage::chunkId).doesNotContain(bibliography);
    }

    @Test
    void aBookThatIsNotReadyInTheSpaceIsNeverSearched() {
        List<Passage> found = search.vector(PassageScope.library(), TOWARDS_A, options(50));
        assertThat(found).extracting(Passage::bookId).doesNotContain(notReady);
        assertThat(search.fullText(PassageScope.library(), "not ready", options(10))).isEmpty();
    }

    @Test
    void aSqlPredicateIsAScope() {
        var predicate = new CollectionMembership.Predicate("cs.book_id = :scope_book", Map.of("scope_book", bookC));
        List<Passage> found = search.vector(PassageScope.booksWhere(predicate), TOWARDS_A, options(5));
        assertThat(found).hasSize(5).extracting(Passage::bookId).containsOnly(bookC);
    }

    @Test
    void aSectionSpanKeepsOnlyChunksInsideItAndOfItsTextGeneration() {
        List<Passage> found = search.vector(PassageScope.span(bookA, 7, 200, 500), TOWARDS_A, options(20));
        assertThat(found).extracting(Passage::coreStart).allMatch(s -> s >= 200 && s < 500);
        assertThat(found).hasSize(3);
        assertThat(search.vector(PassageScope.span(bookA, 8, 200, 500), TOWARDS_A, options(20))).isEmpty();
    }

    @Test
    void fullTextIgnoresAccentsAndCase() {
        List<Passage> found = search.fullText(PassageScope.library(), "CAFE flore", options(5));
        assertThat(found).extracting(Passage::chunkId).containsExactly(cafeChunk);
        assertThat(found.get(0).textRank()).isEqualTo(1);
    }

    @Test
    void aPassageFoundByBothLegsAndNearestComesFirstInThePool() {
        List<Passage> found = search.hybrid(PassageScope.library(), "zebra crossing", new float[] {0, 0, 0, 1},
                options(5));
        assertThat(found.get(0).chunkId()).isEqualTo(bothLegs);
        assertThat(found.get(0).vectorRank()).isEqualTo(1);
        assertThat(found.get(0).textRank()).isEqualTo(1);
        assertThat(found).extracting(Passage::score).isSortedAccordingTo(Comparator.reverseOrder());
    }

    @Test
    void bibliographiesAreOnlyReturnedWhenAskedFor() {
        assertThat(search.fullText(PassageScope.library(), "Zebras", options(5))).extracting(Passage::chunkId)
                .doesNotContain(bibliography);
        assertThat(search.fullText(PassageScope.library(), "Zebras",
                options(5).withKinds(EnumSet.allOf(Kind.class)))).extracting(Passage::chunkId)
                .contains(bibliography);
    }

    @Test
    void aVectorOfAnotherSizeIsRefused() {
        assertThatThrownBy(() -> search.vector(PassageScope.library(), new float[] {1, 0}, options(5)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void anEmptyBookListHoldsNothing() {
        assertThat(search.vector(PassageScope.books(List.of()), TOWARDS_A, options(5))).isEmpty();
    }
}
