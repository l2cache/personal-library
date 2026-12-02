package com.personallibrary.knowledge.internal;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.IntSupplier;

import com.personallibrary.processing.ProcessingService;
import com.personallibrary.processing.StageBusyException;
import com.personallibrary.processing.StageKey;
import com.personallibrary.shared.BookId;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/**
 * The library-wide stages decide about a book against everything the other books made: two books linked at the same
 * time would each create the concepts the other one names. The application is one process, so one turn serialises them;
 * the turn is held for the stage's whole run (a stage that waits for a model holds up the next book, which would wait
 * for the same models). The comparison of a book with the library (OVERLAP) does not need to be alone: books made
 * ready at the same time find each other at their commit ({@code OverlapStage}), so its turn has several places that
 * only bound the load.
 *
 * <p>A book that finds the turn taken does not wait for it: it throws {@link StageBusyException}, the job goes back to
 * the queue and its worker serves other stages. The books that found the turn taken stand in a queue in the order they
 * first came, and only the first of them (as many as there are free places) may take the turn when it comes free, so that a book is not kept waiting by
 * the newcomers behind it; when the turn is released the first of them is made due at once. The queue is memory of this
 * process: a book that does not come back in time (its job was deleted, the process restarted) is dropped from it.
 */
@Component
class KnowledgeLocks {

    /** The pause of the book that is next in line; it is also woken when the turn is released. */
    static final Duration NEXT_PAUSE = Duration.ofSeconds(15);
    /** The pause of the books behind it: they cannot take the turn before it, so they look rarely. */
    static final Duration WAIT_PAUSE = Duration.ofSeconds(60);
    /** How long past its pause a book may be silent before it loses its place (all workers can be busy). */
    static final Duration GRACE = Duration.ofSeconds(90);

    final Turn link;
    final Turn overlap;

    KnowledgeLocks(ObjectProvider<ProcessingService> processing, KnowledgeProperties properties) {
        this.link = new Turn(com.personallibrary.knowledge.KnowledgeStages.LINK, "the linking of another book with the"
                + " concepts of the library", processing);
        this.overlap = new Turn(com.personallibrary.knowledge.KnowledgeStages.OVERLAP, "the comparison of another book"
                + " with the library", processing, properties::getOverlapConcurrency);
    }

    /**
     * The turn of one kind of library-wide work: held by at most {@code capacity} books (one unless the work is safe to
     * run side by side), with the books that found it full in line.
     */
    static final class Turn {

        private final StageKey stage;
        private final String what;
        private final ObjectProvider<ProcessingService> processing;
        private final IntSupplier capacity;
        /** The books in line, first come first; the value is the nanoTime after which the book is given up. */
        private final Map<UUID, Long> line = new LinkedHashMap<>();
        private final Set<UUID> holders = new LinkedHashSet<>();

        Turn(StageKey stage, String what, ObjectProvider<ProcessingService> processing) {
            this(stage, what, processing, () -> 1);
        }

        Turn(StageKey stage, String what, ObjectProvider<ProcessingService> processing, IntSupplier capacity) {
            this.stage = stage;
            this.what = what;
            this.processing = processing;
            this.capacity = capacity;
        }

        /**
         * Takes a place for the book, or throws {@link StageBusyException} (and keeps the book's place in line). A place
         * is free when fewer than the capacity hold one, and goes to the books at the head of the line (as many as there
         * are free places) before any newcomer. The caller releases the place with {@link #leave} in a {@code finally}.
         */
        synchronized void enter(BookId book) {
            UUID id = book.value();
            long now = System.nanoTime();
            line.values().removeIf(deadline -> now - deadline > 0);
            int free = Math.max(0, capacity.getAsInt() - holders.size());
            int before = 0;
            boolean queued = false;
            for (UUID waiting : line.keySet()) {
                if (waiting.equals(id)) {
                    queued = true;
                    break;
                }
                before++;
            }
            if (!queued) {
                before = line.size();
            }
            if (holders.contains(id) || before < free) {
                line.remove(id);
                holders.add(id);
                return;
            }
            Duration pause = before < capacity.getAsInt() ? NEXT_PAUSE : WAIT_PAUSE;
            line.put(id, now + pause.plus(GRACE).toNanos());
            throw new StageBusyException("Waiting for its turn: " + what + (free > 0 ? " is about to start"
                    : holders.size() > 1 ? " is running (" + holders.size() + " at a time)" : " is running")
                    + (before == 0 ? "" : "; " + before + (before == 1 ? " book is" : " books are")
                            + " in line before this one"), pause);
        }

        /** Gives the place back and makes the books at the head of the line, as many as there are free places, due at once. */
        void leave(BookId book) {
            List<UUID> next;
            synchronized (this) {
                holders.remove(book.value());
                int free = Math.max(0, capacity.getAsInt() - holders.size());
                next = line.keySet().stream().limit(free).toList();
            }
            for (UUID id : next) {
                try {
                    ProcessingService service = processing.getIfAvailable();
                    if (service != null) {
                        service.runSoon(new BookId(id), stage);
                    }
                } catch (RuntimeException e) {
                    // the book comes back on its own after its pause
                }
            }
        }

        /** Whether a book holds a place (tests). */
        synchronized boolean held() {
            return !holders.isEmpty();
        }
    }
}
