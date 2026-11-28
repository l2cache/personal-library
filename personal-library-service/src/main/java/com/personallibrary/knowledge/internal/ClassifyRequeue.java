package com.personallibrary.knowledge.internal;

import com.personallibrary.catalog.BookMetadataChanged;
import com.personallibrary.knowledge.ClassificationService;
import com.personallibrary.organization.OwnerTagAdded;
import com.personallibrary.processing.ProcessingService;
import com.personallibrary.processing.StageMemo;
import com.personallibrary.shared.BookId;

import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * A book that was skipped as "not enough to classify" and never classified is queued as soon as the owner gives it
 * something to classify by: a tag, or a description (and the text and sections that arrive later queue the stage
 * through its predecessors). A book that was classified is never queued by itself.
 */
@Component
class ClassifyRequeue {

    private final StageMemo memo;
    private final ProcessingService processing;
    private final BookProfiles profiles;

    ClassifyRequeue(StageMemo memo, ProcessingService processing, BookProfiles profiles) {
        this.memo = memo;
        this.processing = processing;
        this.profiles = profiles;
    }

    @EventListener
    void on(OwnerTagAdded event) {
        requeueIfSkipped(event.bookId());
    }

    @EventListener
    void on(BookMetadataChanged event) {
        requeueIfSkipped(event.bookId());
    }

    private void requeueIfSkipped(BookId bookId) {
        if (memo.latest(bookId, ClassificationService.STAGE, ClassifyStage.P_REPORT).isPresent()
                || !processing.stageStatus(bookId, ClassificationService.STAGE).map("SKIPPED"::equals).orElse(false)
                || !profiles.build(bookId).hasEvidence()) {
            return;
        }
        processing.rerunStage(bookId, ClassificationService.STAGE, false);
    }
}
