package com.personallibrary.processing.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;

import com.personallibrary.catalog.IndexingMode;
import com.personallibrary.processing.SectionTree;
import com.personallibrary.processing.StageKey;

import org.junit.jupiter.api.Test;

/** The tree belongs to the text it was computed from; stages whose output changed run again. */
class SectionTreeGenerationIT extends AbstractSectionIT {

    private long generation(UUID id) {
        return jdbc.queryForObject("SELECT generation FROM book_text WHERE book_id = ?", Long.class, id);
    }

    @Test
    void aNewTextGenerationRunsTheStagesBehindItAgainAndPaysNothingForUnchangedInput() throws Exception {
        UUID id = upload(TocBooks.contentsAtBack("generation-" + System.nanoTime(), true));
        engine.runUntilIdle();
        long first = generation(id);
        assertThat(tree(id).textGeneration()).isEqualTo(first);
        int parse = calls(id, "TOC_PARSE");
        int kinds = calls(id, "SECTION_KIND");

        runAgain(id, "EXTRACT_TEXT");

        long second = generation(id);
        assertThat(second).isGreaterThan(first);
        assertThat(jobStatuses(id).values()).containsOnly("DONE");
        SectionTree tree = tree(id);
        assertThat(tree.textGeneration()).isEqualTo(second);
        assertThat(tree.extractorVersion()).isNotBlank();
        assertThat(tree.source()).isEqualTo(SectionTree.Source.TOC);
        // the same text: every model answer is reused
        assertThat(calls(id, "TOC_PARSE")).isEqualTo(parse);
        assertThat(calls(id, "SECTION_KIND")).isEqualTo(kinds);
        assertCoversTheText(id, tree);
    }

    @Test
    void aTreeOfAnotherGenerationIsNeverServed() throws Exception {
        UUID id = upload(TocBooks.contentsAtBack("generation-stale-" + System.nanoTime(), true));
        engine.runUntilIdle();
        assertThat(sectionService.tree(bookId(id))).isPresent();
        var inside = tree(id).sections().get(1);

        jdbc.update("UPDATE section_tree SET text_generation = text_generation - 1 WHERE book_id = ?", id);

        assertThat(sectionService.tree(bookId(id))).isEmpty();
        assertThat(sectionService.sectionAt(bookId(id), inside.charStart())).isEmpty();
    }

    @Test
    void theSectionOfACharacterIsTheDeepestOneThatHoldsIt() throws Exception {
        UUID id = upload(TocBooks.contentsAtBack("section-at-" + System.nanoTime(), true));
        engine.runUntilIdle();
        SectionTree tree = tree(id);
        var chapter1 = section(tree, "Chapter 1 Memory");
        var short1 = section(tree, "1.1 Short term memory");

        assertThat(sectionService.sectionAt(bookId(id), chapter1.charStart()).orElseThrow().title())
                .isEqualTo("Chapter 1 Memory");
        assertThat(sectionService.sectionAt(bookId(id), short1.charStart() + 5).orElseThrow().title())
                .isEqualTo("1.1 Short term memory");
        assertThat(sectionService.sectionAt(bookId(id), 0).orElseThrow().title()).isEqualTo("Front matter");
        long last = jdbc.queryForObject("SELECT max(char_end) FROM book_page_active WHERE book_id = ?", Long.class, id);
        assertThat(sectionService.sectionAt(bookId(id), last - 1).orElseThrow().title()).isEqualTo("Contents");
        assertThat(sectionService.sectionAt(bookId(id), last)).isEmpty();
    }

    @Test
    void aStageWhoseVersionRoseRunsAgainWithTheStagesBehindIt() throws Exception {
        UUID id = upload(TocBooks.contentsAtBack("version-" + System.nanoTime(), true));
        engine.runUntilIdle();
        assertThat(jdbc.queryForObject("SELECT stage_version FROM processing_job WHERE book_id = ? "
                + "AND stage = 'TOC_LOCATE'", Integer.class, id)).isEqualTo(registry.version(StageKey.TOC_LOCATE));
        // as a book processed before the version existed: version 1
        jdbc.update("UPDATE processing_job SET stage_version = 1 WHERE book_id = ? AND stage = 'TOC_LOCATE'", id);

        engine.enqueue(bookId(id), IndexingMode.SYNC);

        assertThat(jobStatuses(id)).containsEntry("TOC_LOCATE", "PENDING").containsEntry("TOC_PARSE", "PENDING")
                .containsEntry("SECTION_MAP", "PENDING").containsEntry("EXTRACT_TEXT", "DONE")
                .containsEntry("PAGE_LABELS", "DONE");
        engine.runUntilIdle();
        assertThat(jobStatuses(id).values()).containsOnly("DONE");
        // queueing again changes nothing: the versions are current now
        engine.enqueue(bookId(id), IndexingMode.SYNC);
        assertThat(jobStatuses(id).values()).containsOnly("DONE");
    }

    @Test
    void contentsThatNoLongerNeedAParseLeaveNoStaleEntriesBehind() throws Exception {
        UUID id = upload(TocBooks.contentsAtBack("stale-" + System.nanoTime(), true));
        engine.runUntilIdle();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM stage_model_result WHERE book_id = ? "
                + "AND stage = 'TOC_PARSE'", Integer.class, id)).isGreaterThan(0);

        jdbc.update("UPDATE toc_location SET source = 'NONE', page_ranges = '' WHERE book_id = ?", id);
        runAgain(id, "TOC_PARSE");

        assertThat(stageStatus(id, "TOC_PARSE")).isEqualTo("SKIPPED");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM stage_model_result WHERE book_id = ? "
                + "AND stage = 'TOC_PARSE'", Integer.class, id)).isZero();
        runAgain(id, "SECTION_MAP");
        assertThat(tree(id).source()).isEqualTo(SectionTree.Source.HEADINGS);
    }
}
