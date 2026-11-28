package com.personallibrary.processing.internal;

import java.util.List;
import java.util.UUID;

import com.personallibrary.processing.SectionService;
import com.personallibrary.processing.SectionTree;
import com.personallibrary.processing.SectionTree.Section;

import org.springframework.beans.factory.annotation.Autowired;

/** Helpers of the tests that look at the section tree and the model calls behind it. */
abstract class AbstractSectionIT extends AbstractPipelineIT {

    @Autowired
    SectionService sectionService;

    SectionTree tree(UUID book) {
        return sectionService.tree(bookId(book)).orElseThrow();
    }

    Section section(SectionTree tree, String title) {
        return tree.sections().stream().filter(s -> s.title().equals(title)).findFirst()
                .orElseThrow(() -> new AssertionError("No section '" + title + "' in "
                        + tree.sections().stream().map(Section::title).toList()));
    }

    List<String> titles(SectionTree tree) {
        return tree.sections().stream().map(Section::title).toList();
    }

    int calls(UUID book, String purpose) {
        return jdbc.queryForObject("SELECT count(*) FROM llm_call WHERE book_id = ? AND purpose = ?", Integer.class,
                book, purpose);
    }

    /** Puts a finished stage back to PENDING, as a retry or a re-run would, and runs it again. */
    void runAgain(UUID book, String stage) {
        jdbc.update("""
                UPDATE processing_job SET status = 'PENDING', run_after = now(), lease_owner = NULL,
                    lease_until = NULL, finished_at = NULL WHERE book_id = ? AND stage = ?""", book, stage);
        engine.runUntilIdle();
    }

    String stageStatus(UUID book, String stage) {
        return jobStatuses(book).get(stage);
    }

    String stageSummary(UUID book, String stage) {
        return jdbc.queryForObject("SELECT summary FROM processing_job WHERE book_id = ? AND stage = ?", String.class,
                book, stage);
    }
}
