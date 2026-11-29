package com.personallibrary.knowledge.internal;

import static com.personallibrary.retrieval.RetrievalLibrary.sec;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import com.personallibrary.processing.EmbeddingSpaces;
import com.personallibrary.processing.SectionTree.Kind;
import com.personallibrary.retrieval.RetrievalLibrary;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * The SUMMARIZE stage on a seeded book of one chapter with two leaf sections and one more chapter that is a leaf itself:
 * three leaf summaries, one chapter summary and one book summary, in both indexing modes, reused when nothing changed and
 * made again only where the text changed and above it.
 */
class SummarizeStageIT extends AbstractClassifyIT {

    @Autowired
    SummaryStubs.Controls summaryControls;
    @Autowired
    com.personallibrary.model.StubBatchControl batchControl;
    @Autowired
    com.personallibrary.knowledge.SectionSummaries sectionSummaries;
    @Autowired
    com.personallibrary.model.EmbeddingGateway embeddings;
    @Autowired
    EmbeddingSpaces spaces;
    @Autowired
    com.personallibrary.catalog.IndexingProgress progress;

    @AfterEach
    void resetSummaryStubs() {
        summaryControls.reset();
    }

    /** About 2,100 characters of text that is different for every {@code tag}. */
    private static String text(String tag) {
        StringBuilder text = new StringBuilder();
        for (int i = 0; text.length() < 2100; i++) {
            text.append("The ").append(tag).append(" paragraph number ").append(i)
                    .append(" explains one idea of the section in plain words. ");
        }
        return text.toString();
    }

    private RetrievalLibrary.Seeded seed(UUID book, long generation, String secondLeaf) {
        RetrievalLibrary.Seeded seeded = new RetrievalLibrary(jdbc, embeddings, spaces, progress).seed(book, generation,
                false, true, List.of(
                sec("Part One", Kind.CHAPTER, -1),
                sec("Roots", Kind.SECTION, 0, text("roots")),
                sec("Repositories", Kind.SECTION, 0, text(secondLeaf)),
                sec("Factories", Kind.CHAPTER, -1, text("factories"))));
        // the chunker stores a hash of the text; the seeder stores the id, which would make every chunk look changed
        jdbc.update("UPDATE chunk SET text_hash = md5(text) WHERE book_id = ?", book);
        return seeded;
    }

    private void start(UUID book) {
        jdbc.update("UPDATE processing_job SET status = 'PENDING', run_after = now(), attempts = 0 WHERE book_id = ? "
                + "AND stage = 'SUMMARIZE'", book);
    }

    private int summaries(UUID book, String level) {
        return jdbc.queryForObject("SELECT count(*) FROM section_summary WHERE book_id = ? AND level = ?", Integer.class,
                book, level);
    }

    @Test
    void summarisesLeavesThenChaptersThenTheBookInSyncMode() throws Exception {
        UUID book = upload("Summary Book " + System.nanoTime(), null);
        RetrievalLibrary.Seeded seeded = seed(book, 1, "repositories");
        start(book);

        engine.runUntilIdle();

        assertThat(stageStatus(book, "SUMMARIZE")).isEqualTo("DONE");
        assertThat(summaries(book, "LEAF")).isEqualTo(3);
        assertThat(summaries(book, "CHAPTER")).isEqualTo(1);
        assertThat(summaries(book, "BOOK")).isEqualTo(1);
        assertThat(summaryControls.sectionRequests.get()).isEqualTo(4);
        assertThat(summaryControls.bookRequests.get()).isEqualTo(1);
        assertThat(stageSummary(book, "SUMMARIZE")).contains("5 model calls");
        // every summary names the chunks it rests on, and a summary of a section names chunks of that section only
        List<UUID> rootChunks = new ArrayList<>();
        for (int i = 0; i < seeded.chunkIds().size(); i++) {
            if (seeded.chunkSections().get(i) == 1) {
                rootChunks.add(seeded.chunkIds().get(i));
            }
        }
        List<UUID> supports = jdbc.queryForObject("SELECT supporting_chunk_ids FROM section_summary WHERE book_id = ? AND "
                + "section_id = ?", (rs, n) -> List.of((UUID[]) rs.getArray(1).getArray()), book,
                seeded.sectionIds().get(1));
        assertThat(supports).isNotEmpty().isSubsetOf(rootChunks);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM section_summary WHERE book_id = ? AND cardinality("
                + "supporting_chunk_ids) = 0", Integer.class, book)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM llm_call WHERE book_id = ? AND purpose LIKE 'SUMMARIZE%' "
                + "AND mode = 'ONLINE'", Integer.class, book)).isEqualTo(5);
        assertThat(indexingStatus(book)).as("an enrichment does not decide the indexing status").isNotNull();
    }

    @Test
    void aRunThatRepeatsAsksNoModelAndAChangedSectionAsksAgainForItselfAndAboveOnly() throws Exception {
        UUID book = upload("Summary Book " + System.nanoTime(), null);
        seed(book, 1, "repositories");
        start(book);
        engine.runUntilIdle();
        summaryControls.reset();

        start(book);
        engine.runUntilIdle();
        assertThat(stageStatus(book, "SUMMARIZE")).isEqualTo("DONE");
        assertThat(summaryControls.sectionRequests.get()).isZero();
        assertThat(summaryControls.bookRequests.get()).isZero();
        assertThat(stageSummary(book, "SUMMARIZE")).contains("no model call");

        // the text is chunked again with a change in one section: new section ids, a new text generation
        seed(book, 2, "changed repositories");
        start(book);
        engine.runUntilIdle();

        assertThat(stageStatus(book, "SUMMARIZE")).isEqualTo("DONE");
        assertThat(summaryControls.sectionRequests.get()).as("the changed leaf and the chapter above it").isEqualTo(2);
        assertThat(summaryControls.bookRequests.get()).isEqualTo(1);
        assertThat(summaries(book, "LEAF")).isEqualTo(3);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM section_summary WHERE book_id = ? AND text_generation = 2",
                Integer.class, book)).isEqualTo(5);
    }

    @Test
    void aFailingVendorFailsTheStageWithoutStoringAHalfBook() throws Exception {
        UUID book = upload("Summary Book " + System.nanoTime(), null);
        seed(book, 1, "repositories");
        summaryControls.fail = true;
        start(book);

        engine.runUntilIdle();

        assertThat(stageStatus(book, "SUMMARIZE")).isNotEqualTo("DONE");
        assertThat(summaries(book, "BOOK")).isZero();
    }

    @Test
    void aBookWithoutEnoughTextIsSkippedWithTheReason() throws Exception {
        UUID book = upload("Tiny Book " + System.nanoTime(), null);
        new RetrievalLibrary(jdbc, embeddings, spaces, progress).seed(book, 1, false, true,
                List.of(sec("Only", Kind.CHAPTER, -1, "Short text.")));
        start(book);

        engine.runUntilIdle();

        assertThat(stageStatus(book, "SUMMARIZE")).isEqualTo("SKIPPED");
        assertThat(stageSummary(book, "SUMMARIZE")).contains("enough text");
        assertThat(summaries(book, "BOOK")).isZero();
    }

    @Test
    void inBatchModeTheLeavesGoInOneBatchTheChapterInTheNextAndTheBookIsOnline() throws Exception {
        UUID book = upload("Summary Book " + System.nanoTime(), "BATCH");
        seed(book, 1, "repositories");
        start(book);

        for (int i = 0; i < 8 && !"DONE".equals(stageStatus(book, "SUMMARIZE")); i++) {
            turn();
        }

        assertThat(stageStatus(book, "SUMMARIZE")).isEqualTo("DONE");
        assertThat(summaries(book, "LEAF")).isEqualTo(3);
        assertThat(summaries(book, "CHAPTER")).isEqualTo(1);
        assertThat(summaries(book, "BOOK")).isEqualTo(1);
        assertThat(calls(book, "SUMMARIZE_SECTION", "BATCH")).isEqualTo(4);
        assertThat(calls(book, "SUMMARIZE_SECTION", "ONLINE")).as("no online call for batchable work").isZero();
        assertThat(calls(book, "SUMMARIZE_BOOK", "ONLINE")).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(DISTINCT model_batch_id) FROM llm_call WHERE book_id = ? AND "
                + "purpose = 'SUMMARIZE_SECTION' AND mode = 'BATCH'", Integer.class, book))
                .as("the leaves in one vendor batch, the chapter in the next").isEqualTo(2);
    }

    @Test
    void aSectionThatCannotBeSummarisedIsAGapTheChapterAndBookAreWrittenAroundItAndARetryFillsOnlyTheGap()
            throws Exception {
        UUID book = upload("Summary Book " + System.nanoTime(), null);
        RetrievalLibrary.Seeded seeded = seed(book, 1, "repositories");
        summaryControls.emptyFor = "Roots";
        start(book);

        engine.runUntilIdle();

        assertThat(stageStatus(book, "SUMMARIZE")).as("a gap does not fail the stage").isEqualTo("DONE");
        assertThat(summaries(book, "LEAF")).isEqualTo(2);
        assertThat(summaries(book, "CHAPTER")).as("written around the gap").isEqualTo(1);
        assertThat(summaries(book, "BOOK")).isEqualTo(1);
        // the gap leaf was asked for twice (its attempts), the others once, plus the chapter
        assertThat(summaryControls.sectionRequests.get()).isEqualTo(5);
        assertThat(stageSummary(book, "SUMMARIZE")).contains("1 of 4 parts could not be summarised")
                .contains("\"Roots\"");
        var gaps = sectionSummaries.gaps(new com.personallibrary.shared.BookId(book));
        assertThat(gaps).singleElement().satisfies(g -> {
            assertThat(g.title()).isEqualTo("Roots");
            assertThat(g.sectionId()).isEqualTo(seeded.sectionIds().get(1));
            assertThat(g.reason()).contains("no usable summary");
        });
        assertThat(jdbc.queryForObject("SELECT attempts FROM summary_gap WHERE book_id = ?", Integer.class, book))
                .as("attempts start again in the next run").isZero();
        // the chapter rests on the text of the gap as well as on the summary of the other leaf
        List<UUID> rootChunks = new ArrayList<>();
        for (int i = 0; i < seeded.chunkIds().size(); i++) {
            if (seeded.chunkSections().get(i) == 1) {
                rootChunks.add(seeded.chunkIds().get(i));
            }
        }
        List<UUID> chapterSupports = jdbc.queryForObject("SELECT supporting_chunk_ids FROM section_summary WHERE "
                + "book_id = ? AND level = 'CHAPTER'", (rs, n) -> List.of((UUID[]) rs.getArray(1).getArray()), book);
        assertThat(chapterSupports).containsAnyElementsOf(rootChunks);

        // the model works again: only the gap and what is above it are asked for
        summaryControls.reset();
        start(book);
        engine.runUntilIdle();

        assertThat(stageStatus(book, "SUMMARIZE")).isEqualTo("DONE");
        assertThat(summaryControls.sectionRequests.get()).as("the gap and the chapter above it").isEqualTo(2);
        assertThat(summaryControls.bookRequests.get()).isEqualTo(1);
        assertThat(summaries(book, "LEAF")).isEqualTo(3);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM summary_gap WHERE book_id = ?", Integer.class, book)).isZero();
        assertThat(stageSummary(book, "SUMMARIZE")).doesNotContain("could not be summarised");
    }

    @Test
    void aGapRowOfASectionThatIsNoUnitAnymoreIsRemovedAndNeverNamedToAReader() throws Exception {
        UUID book = upload("Summary Book " + System.nanoTime(), null);
        seed(book, 1, "repositories");
        summaryControls.emptyFor = "Roots";
        start(book);
        engine.runUntilIdle();
        // the outline changed without a new text: a row stays of a section that is no unit now
        UUID gone = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO summary_gap (book_id, section_id, level, title, heading_path, char_start, char_end,
                    text_generation, input_hash, attempts, reason)
                SELECT book_id, ?, 'LEAF', 'Vanished section', 'Part One > Vanished section', 0, 10, text_generation,
                    'old', 0, 'no usable summary'
                FROM summary_gap WHERE book_id = ?""", gone, book);
        assertThat(sectionSummaries.gaps(new com.personallibrary.shared.BookId(book))).extracting(g -> g.title())
                .contains("Vanished section");

        start(book);
        engine.runUntilIdle();

        assertThat(stageStatus(book, "SUMMARIZE")).isEqualTo("DONE");
        assertThat(sectionSummaries.gaps(new com.personallibrary.shared.BookId(book))).extracting(g -> g.title())
                .containsExactly("Roots");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM summary_gap WHERE book_id = ?", Integer.class, book))
                .isEqualTo(1);
    }

    @Test
    void requestsThatErrorAtTheVendorAreAnAttemptEachAndTheUnitsBecomeGapsInsteadOfBeingAskedForEver() throws Exception {
        UUID book = upload("Summary Book " + System.nanoTime(), "BATCH");
        seed(book, 1, "repositories");
        batchControl.failNextRequests(6); // the three leaf requests of two rounds
        start(book);

        try {
            for (int i = 0; i < 12 && !"DONE".equals(stageStatus(book, "SUMMARIZE")); i++) {
                turn();
            }
        } finally {
            batchControl.failNextRequests(0);
        }

        assertThat(stageStatus(book, "SUMMARIZE")).as("the stage finishes").isEqualTo("DONE");
        var gaps = sectionSummaries.gaps(new com.personallibrary.shared.BookId(book));
        assertThat(gaps).isNotEmpty().allSatisfy(g -> assertThat(g.reason())
                .isEqualTo("The vendor reported an error for the request"));
        assertThat(gaps.size() + summaries(book, "LEAF")).as("every leaf has a summary or is a gap").isEqualTo(3);
        assertThat(summaries(book, "CHAPTER")).as("written around the gaps").isEqualTo(1);
        assertThat(stageSummary(book, "SUMMARIZE")).contains("could not be summarised");
    }

    @Test
    void aGapInBatchModeIsRecordedAfterTheAttemptsOfTheRoundsAndTheStageStillFinishes() throws Exception {
        UUID book = upload("Summary Book " + System.nanoTime(), "BATCH");
        seed(book, 1, "repositories");
        summaryControls.emptyFor = "Roots";
        start(book);

        for (int i = 0; i < 10 && !"DONE".equals(stageStatus(book, "SUMMARIZE")); i++) {
            turn();
        }

        assertThat(stageStatus(book, "SUMMARIZE")).isEqualTo("DONE");
        assertThat(summaries(book, "LEAF")).isEqualTo(2);
        assertThat(summaries(book, "CHAPTER")).isEqualTo(1);
        assertThat(summaries(book, "BOOK")).isEqualTo(1);
        assertThat(stageSummary(book, "SUMMARIZE")).contains("1 of 4 parts could not be summarised");
        assertThat(calls(book, "SUMMARIZE_SECTION", "ONLINE")).as("no online call for batchable work").isZero();
    }
}
