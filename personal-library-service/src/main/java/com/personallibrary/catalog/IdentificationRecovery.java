package com.personallibrary.catalog;

import java.util.List;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Completes books that were stored but never identified, which happens when the process stops between the upload
 * transaction and the transaction that applies the identification. Runs once after startup, in the background, through
 * the same path as the upload (so a model that is unavailable ends in the fallback identification).
 */
@Component
class IdentificationRecovery {

    private static final Logger log = LoggerFactory.getLogger(IdentificationRecovery.class);

    private final IdentificationService identification;

    IdentificationRecovery(IdentificationService identification) {
        this.identification = identification;
    }

    @EventListener(ApplicationReadyEvent.class)
    void onStartup() {
        List<UUID> pending = identification.pending();
        if (pending.isEmpty()) {
            return;
        }
        log.info("Completing the identification of {} stored book(s) left pending by an earlier run", pending.size());
        Thread.ofPlatform().name("identification-recovery").daemon().start(() -> recover(pending));
    }

    /** Completes each pending book; a failure of one does not stop the others. Returns how many were completed. */
    int recover(List<UUID> pending) {
        int completed = 0;
        for (UUID id : pending) {
            try {
                Book done = identification.complete(id, null).filter(Book::catalogReady).orElse(null);
                if (done != null) {
                    log.info("Book {} is catalog-ready ({})", done.id(), done.identificationStatus().state());
                    completed++;
                }
            } catch (RuntimeException e) {
                log.warn("The identification of book {} could not be completed, it stays pending: {}", id,
                        e.toString());
            }
        }
        return completed;
    }

    /** Recovers every pending book now, in the calling thread. */
    int recoverNow() {
        return recover(identification.pending());
    }
}
