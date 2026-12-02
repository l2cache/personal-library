package com.personallibrary.processing;

import java.util.Optional;

import com.personallibrary.catalog.IndexingMode;
import com.personallibrary.processing.internal.JobEngine;
import com.personallibrary.processing.internal.TocLocations;
import com.personallibrary.shared.BookId;

import org.springframework.stereotype.Service;

/** Entry point of the processing module for other modules and the REST controller. */
@Service
public class ProcessingService {

    private final JobEngine engine;
    private final TocLocations tocLocations;

    ProcessingService(JobEngine engine, TocLocations tocLocations) {
        this.engine = engine;
        this.tocLocations = tocLocations;
    }

    /** Queues the stages the book lacks (all of them for a new book). Idempotent. */
    public void start(BookId bookId, IndexingMode mode) {
        engine.enqueue(bookId, mode);
    }

    /**
     * The stage list of a book with status and timings.
     *
     * @throws com.personallibrary.shared.ApiException {@code BOOK_NOT_FOUND} (404)
     */
    /** The status of one stage of the book; empty when the book has no job for it. */
    public Optional<String> stageStatus(BookId bookId, StageKey stage) {
        return engine.view(bookId).stages().stream().filter(v -> v.stage().equals(stage)).map(v -> v.status())
                .findFirst();
    }

    public ProcessingView view(BookId bookId) {
        return engine.view(bookId);
    }

    /** Puts the failed stages of a book back in the queue and returns the new state. */
    public ProcessingView retry(BookId bookId) {
        engine.retryFailed(bookId);
        return engine.view(bookId);
    }

    /**
     * Queues a finished stage of the book again at the owner's request; with {@code forgetAnswers} the stage asks its
     * models again instead of reusing the answers it stored. Returns whether the stage was queued (a stage that is
     * running or waits is left alone).
     */
    public boolean rerunStage(BookId bookId, StageKey stage, boolean forgetAnswers) {
        return rerunStage(bookId, stage, forgetAnswers, java.util.Set.of());
    }

    /**
     * As {@link #rerunStage(BookId, StageKey, boolean)}; the stored answers of the {@code keep} purposes survive the
     * forgetting (the record of the last finished run, which the owner keeps seeing until a new one finishes).
     */
    public boolean rerunStage(BookId bookId, StageKey stage, boolean forgetAnswers, java.util.Set<String> keep) {
        engine.view(bookId);
        return engine.rerun(bookId, stage, forgetAnswers, keep) > 0;
    }

    /**
     * Changes how the book is indexed from now on and returns the new state; see {@link JobEngine#switchMode}.
     *
     * @throws com.personallibrary.shared.ApiException {@code BOOK_NOT_FOUND} (404)
     */
    public ProcessingView switchMode(BookId bookId, IndexingMode mode) {
        engine.view(bookId);
        engine.switchMode(bookId, mode);
        return engine.view(bookId);
    }

    /**
     * A stage that waits for its turn ({@link StageBusyException}) is due now, because the turn came free. Returns
     * whether the book had such a queued job; a running or finished job is left alone.
     */
    public boolean runSoon(BookId bookId, StageKey stage) {
        return engine.runSoon(bookId, stage);
    }

    /** Where the table of contents is, empty until {@code TOC_LOCATE} ran. */
    public Optional<TocLocation> tocLocation(BookId bookId) {
        return tocLocations.find(bookId);
    }
}
