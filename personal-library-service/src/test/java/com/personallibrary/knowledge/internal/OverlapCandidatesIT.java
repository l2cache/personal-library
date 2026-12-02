package com.personallibrary.knowledge.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

import com.personallibrary.processing.BookIndex;
import com.personallibrary.processing.BookIndex.PlacedChunk;
import com.personallibrary.processing.EmbeddingSpace;
import com.personallibrary.shared.BookId;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The candidate search of OVERLAP in one pass over all the other books finds exactly what the search of one book at a
 * time found: the same matches (anchor, chunk, similarity) and the same pairs of sections, on seeded books whose texts
 * overlap to different degrees. The one-book-at-a-time statement is kept here as the reference.
 */
class OverlapCandidatesIT extends AbstractKnowledgeIT {

    @Autowired
    OverlapStage stage;
    @Autowired
    BookIndex index;
    @Autowired
    JdbcClient client;

    /** The statement the stage used before the single pass: the nearest chunks of one other book for every anchor. */
    static List<OverlapStage.Match> legacyMatches(JdbcClient client, EmbeddingSpace space, List<UUID> anchors,
            UUID other) {
        String d = Integer.toString(space.dimensions());
        return client.sql("SELECT ea.chunk_id, m.chunk_id, 1 - m.dist FROM chunk_embedding ea CROSS JOIN"
                + " LATERAL (SELECT eb.chunk_id, (eb.embedding::vector(" + d + ") <=> ea.embedding::vector(" + d
                + ")) AS dist FROM chunk_embedding eb JOIN chunk cb ON cb.id = eb.chunk_id WHERE eb.space_id = :space"
                + " AND eb.book_id = :other AND cb.section_kind IN ('PART', 'CHAPTER', 'SECTION', 'APPENDIX')"
                + " ORDER BY ((eb.embedding::vector(" + d + ") <=> ea.embedding::vector(" + d + ")) + 0) LIMIT :k) m"
                + " WHERE ea.space_id = :space AND ea.chunk_id = ANY (CAST(:anchors AS uuid[])) AND m.dist <= :dist")
                .param("space", space.id()).param("other", other).param("k", KnowledgeRules.MATCHES_PER_ANCHOR)
                .param("anchors", "{" + anchors.stream().map(UUID::toString).collect(Collectors.joining(",")) + "}")
                .param("dist", 1 - KnowledgeRules.MATCH_SIMILARITY)
                .query((rs, n) -> new OverlapStage.Match(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        other, rs.getDouble(3))).list();
    }

    private static String key(OverlapStage.Match m) {
        return m.book() + "|" + m.anchor() + "|" + m.chunk() + "|" + Math.round(m.similarity() * 1e9);
    }

    @Test
    void theSinglePassFindsTheMatchesAndPairsOfTheSearchOfOneBookAtATime() throws Exception {
        String suffix = Long.toString(System.nanoTime());
        // every book reads some of the shared prose, some of the prose of its neighbour and some of its own
        String[] words = {"aggregates", "repositories", "invariants", "projections", "sagas", "ledgers"};
        List<UUID> books = new ArrayList<>();
        for (int b = 0; b < 9; b++) {
            List<com.personallibrary.retrieval.RetrievalLibrary.Sec> chapters = new ArrayList<>();
            for (int c = 0; c < 4; c++) {
                String text = c == 0 ? prose(1800, words[b % 6], words[(b + 1) % 6])
                        : c == 1 ? prose(1800, words[(b + 2) % 6]) + " " + lore(900, "b" + b + "c" + c)
                        : lore(1800, "own" + b + "x" + c);
                // a few words of their own keep every chunk's vector different: equal distances would make the order of
                // the two nearest chunks of an anchor arbitrary in the one-book search
                chapters.add(chapter("Book " + b + " chapter " + c,
                        text.substring(0, text.length() / 2) + " " + lore(150, "u" + b + "x" + c + "p"),
                        text.substring(text.length() / 2) + " " + lore(150, "u" + b + "x" + c + "q")));
            }
            books.add(book("Candidates " + b + " " + suffix, null, chapters.toArray(
                    new com.personallibrary.retrieval.RetrievalLibrary.Sec[0])));
        }
        EmbeddingSpace space = spaces.active();
        UUID self = books.get(0);
        List<PlacedChunk> mine = index.contentOutline(new BookId(self));
        List<UUID> anchors = mine.stream().map(PlacedChunk::id).toList();
        List<UUID> others = books.subList(1, books.size());

        List<OverlapStage.Match> legacy = new ArrayList<>();
        others.forEach(o -> legacy.addAll(legacyMatches(client, space, anchors, o)));
        List<OverlapStage.Match> single = stage.matches(space, anchors, others);

        assertThat(legacy).as("the seeded books do overlap").hasSizeGreaterThan(5);
        assertThat(single.stream().map(OverlapCandidatesIT::key).sorted().toList())
                .isEqualTo(legacy.stream().map(OverlapCandidatesIT::key).sorted().toList());
        assertThat(single.stream().map(OverlapStage.Match::book).distinct().count()).as("not every book matches")
                .isBetween(2L, (long) others.size());

        // and the pairs of sections of every book that has matches
        Map<UUID, PlacedChunk> mineById = mine.stream().collect(Collectors.toMap(PlacedChunk::id, c -> c));
        for (UUID other : others) {
            Map<UUID, PlacedChunk> theirs = index.contentOutline(new BookId(other)).stream()
                    .collect(Collectors.toMap(PlacedChunk::id, c -> c));
            var expected = OverlapStage.pairsOf(legacy.stream().filter(m -> m.book().equals(other)).toList(), mineById,
                    theirs);
            var actual = OverlapStage.pairsOf(single.stream().filter(m -> m.book().equals(other)).toList(), mineById,
                    theirs);
            assertThat(describe(actual)).isEqualTo(describe(expected));
        }
    }

    @Test
    void theSearchThroughTheChunkIndexFindsTheMatchesOfTheSinglePassWhenItsNeighboursAreAllTheChunks()
            throws Exception {
        String suffix = Long.toString(System.nanoTime());
        String[] words = {"aggregates", "repositories", "invariants", "projections"};
        List<UUID> books = new ArrayList<>();
        for (int b = 0; b < 5; b++) {
            List<com.personallibrary.retrieval.RetrievalLibrary.Sec> chapters = new ArrayList<>();
            for (int c = 0; c < 3; c++) {
                String text = c == 0 ? prose(1800, words[b % 4]) : c == 1 ? prose(1800, words[(b + 1) % 4]) + " "
                        + lore(900, "b" + b + "c" + c) : lore(1800, "own" + b + "x" + c);
                chapters.add(chapter("Index book " + b + " chapter " + c, text.substring(0, text.length() / 2) + " "
                        + lore(150, "u" + b + "x" + c + "p"), text.substring(text.length() / 2) + " "
                        + lore(150, "u" + b + "x" + c + "q")));
            }
            books.add(book("Index " + b + " " + suffix, null, chapters.toArray(
                    new com.personallibrary.retrieval.RetrievalLibrary.Sec[0])));
        }
        EmbeddingSpace space = spaces.active();
        UUID self = books.get(0);
        List<PlacedChunk> mine = index.contentOutline(new BookId(self));
        List<UUID> anchors = mine.stream().map(PlacedChunk::id).toList();
        List<UUID> others = books.subList(1, books.size());
        Map<UUID, PlacedChunk> mineById = mine.stream().collect(Collectors.toMap(PlacedChunk::id, c -> c));

        var near = stage.candidateSections(space, anchors, mineById, self, others, 100_000);
        assertThat(near).as("sections of every other book are candidates").isNotEmpty();
        assertThat(near.stream().map(OverlapStage.SectionLink::book).distinct().count()).isBetween(2L, 4L);
        List<OverlapStage.Match> through = stage.matchesInSections(space, anchors, near);
        List<OverlapStage.Match> single = stage.matches(space, anchors, others);

        assertThat(single).hasSizeGreaterThan(5);
        assertThat(through.stream().map(OverlapCandidatesIT::key).sorted().toList())
                .isEqualTo(single.stream().map(OverlapCandidatesIT::key).sorted().toList());

        // one nearest chunk per anchor finds fewer sections, each of which does hold a match
        var nearest = stage.candidateSections(space, anchors, mineById, self, others, 1);
        assertThat(nearest).isNotEmpty().hasSizeLessThanOrEqualTo(near.size());
        assertThat(stage.matchesInSections(space, anchors, nearest)).isNotEmpty()
                .allSatisfy(m -> assertThat(m.similarity()).isGreaterThanOrEqualTo(KnowledgeRules.MATCH_SIMILARITY));
        // and the chunks of the book itself are never its own candidates
        assertThat(near).noneMatch(l -> l.book().equals(self));
    }

    /** The pair without which of its matches are the samples: the one-book search lists the matches in no order. */
    private static List<String> describe(List<OverlapStage.SectionPair> pairs) {
        return pairs.stream().sorted(Comparator.comparing((OverlapStage.SectionPair p) -> p.sectionA.toString())
                .thenComparing(p -> p.sectionB.toString())).map(p -> p.sectionA + "|" + p.sectionB + "|" + p.matches + "|"
                        + Math.round(p.sum * 1e9) + "|" + p.bestA.id() + "|" + p.bestB.id() + "|"
                        + p.samples.size()).toList();
    }
}
