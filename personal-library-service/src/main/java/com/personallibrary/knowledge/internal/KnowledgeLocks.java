package com.personallibrary.knowledge.internal;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import com.personallibrary.processing.ProcessingService;
import com.personallibrary.processing.StageBusyException;
import com.personallibrary.processing.StageKey;
import com.personallibrary.shared.BookId;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/**
 * The library-wide stages decide about a book against everything the other books made: two books linked at the same
 * time would each create the concepts the other one names, and two books made ready at the same time would not see each
 * other's overlap. The application is one process, so one turn per kind of work serialises them; the turn is held for
 * the stage's whole run (a stage that waits for a model holds up the next book, which would wait for the same models).
 *
 * <p>A book that finds the turn taken does not wait for it: it throws {@link StageBusyException}, the job goes back to
 * the queue and its worker serves other stages. The books that found the turn taken stand in a queue in the order they
 * first came, and only the first of them may take the turn when it comes free, so that a book is not kept waiting by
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

    KnowledgeLocks(ObjectProvider<ProcessingService> processing) {
        this.link = new Turn(com.personallibrary.knowledge.KnowledgeStages.LINK, "the linking of another book with the"
                + " concepts of the library", processing);
        this.overlap = new Turn(com.personallibrary.knowledge.KnowledgeStages.OVERLAP, "the comparison of another book"
                + " with the library", processing);
    }

    /** The turn of one kind of library-wide work: held by at most one book, with the books that found it taken in line. */
    static final class Turn {

        private final StageKey stage;
        private final String what;
        private final ObjectProvider<ProcessingService> processing;
        /** The books in line, first come first; the value is the nanoTime after which the book is given up. */
        private final Map<UUID, Long> line = new LinkedHashMap<>();
        private UUID holder;

        Turn(StageKey stage, String what, ObjectProvider<ProcessingService> processing) {
            this.stage = stage;
            this.what = what;
            this.processing = processing;
        }

        /**
         * Takes the turn for the book, or throws {@link StageBusyException} (and keeps the book's place in line). The
         * caller releases the turn with {@link #leave} in a {@code finally}.
         */
        synchronized void enter(BookId book) {
            UUID id = book.value();
            long now = System.nanoTime();
            line.values().removeIf(deadline -> now - deadline > 0);
            UUID first = line.isEmpty() ? null : line.keySet().iterator().next();
            if (holder == null && (first == null || first.equals(id))) {
                line.remove(id);
                holder = id;
                return;
            }
            int before = 0;
            for (UUID waiting : line.keySet()) {
                if (waiting.equals(id)) {
                    break;
                }
                before++;
            }
            Duration pause = before == 0 ? NEXT_PAUSE : WAIT_PAUSE;
            line.put(id, now + pause.plus(GRACE).toNanos());
            throw new StageBusyException("Waiting for its turn: " + what + (holder == null ? " is about to start"
                    : " is running") + (before == 0 ? "" : "; " + before + (before == 1 ? " book is" : " books are")
                            + " in line before this one"), pause);
        }

        /** Gives the turn back and makes the next book in line due at once. */
        void leave(BookId book) {
            UUID next;
            synchronized (this) {
                if (book.value().equals(holder)) {
                    holder = null;
                }
                next = line.isEmpty() ? null : line.keySet().iterator().next();
            }
            if (next != null) {
                try {
                    ProcessingService service = processing.getIfAvailable();
                    if (service != null) {
                        service.runSoon(new BookId(next), stage);
                    }
                } catch (RuntimeException e) {
                    // the book comes back on its own after its pause
                }
            }
        }

        /** Whether a book holds the turn (tests). */
        synchronized boolean held() {
            return holder != null;
        }
    }
}
