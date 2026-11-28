package com.personallibrary.processing.internal;

import com.personallibrary.catalog.CoverService;
import com.personallibrary.processing.Stage;
import com.personallibrary.processing.StageContext;
import com.personallibrary.processing.StageKey;
import com.personallibrary.processing.StageOutcome;

import org.springframework.stereotype.Component;

/**
 * Backfills the cover of a book that has none: books catalogued before covers existed, or whose first page could not
 * be rendered at upload. A book with a cover finishes at once.
 */
@Component
class CoverStage implements Stage {

    private final CoverService covers;

    CoverStage(CoverService covers) {
        this.covers = covers;
    }

    @Override
    public StageKey key() {
        return StageKey.COVER;
    }

    @Override
    public StageOutcome runOnline(StageContext context) {
        return switch (covers.ensureCover(context.bookId())) {
            case PRESENT -> StageOutcome.done("Cover already present");
            case CREATED -> StageOutcome.done("Cover rendered from page 1");
            case UNAVAILABLE -> StageOutcome.done("Page 1 could not be rendered; the book has no cover");
        };
    }
}
