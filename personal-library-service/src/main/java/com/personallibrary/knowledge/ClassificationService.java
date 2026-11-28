package com.personallibrary.knowledge;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.Set;

import com.personallibrary.catalog.BookService;
import com.personallibrary.processing.ProcessingService;
import com.personallibrary.processing.StageKey;
import com.personallibrary.processing.StageMemo;
import com.personallibrary.shared.ApiException;
import com.personallibrary.shared.BookId;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

/**
 * What the owner can ask of the classification of a book: why it came out as it did, and to do it again.
 *
 * <p>Doing it again has two forms, because the models are paid per call. <em>Re-classify</em> queues the stage and
 * reuses every stored answer whose inputs did not change (a changed description, a new owner tag, new categories or a
 * new prompt revision are re-asked, nothing else): it is cheap and safe to press. <em>Ask the models again</em>
 * ({@code force}) forgets the stored answers and pays for all of them; it is refused while a run is queued or running
 * and for {@link #COOLDOWN} after the last one. The record of the last finished run stays visible while a new one runs.
 */
@Service
public class ClassificationService {

    /** The pipeline stage that classifies a book. */
    public static final StageKey STAGE = new StageKey("CLASSIFY");

    /** The shortest time between two explicit "ask the models again" runs of one book. */
    public static final Duration COOLDOWN = Duration.ofMinutes(10);

    static final String REPORT = "REPORT";
    static final String FORCED = "FORCED";

    /**
     * @param report      the last finished run; null until one finished
     * @param completedAt when it finished
     * @param running     a run is queued, running or waiting, so the report may be about to change
     * @param nextForceAt when "ask the models again" is allowed next; null when it is allowed now
     */
    public record Status(ClassificationReport report, Instant completedAt, boolean running, Instant nextForceAt) {
    }

    private final StageMemo memo;
    private final ProcessingService processing;
    private final BookService books;
    private final JsonMapper json;

    ClassificationService(StageMemo memo, ProcessingService processing, BookService books, JsonMapper json) {
        this.memo = memo;
        this.processing = processing;
        this.books = books;
        this.json = json;
    }

    /**
     * What the last finished run found; empty until a run finished.
     *
     * @throws ApiException {@code BOOK_NOT_FOUND} (404)
     */
    public Optional<ClassificationReport> report(BookId bookId) {
        books.requireExists(bookId);
        return memo.latest(bookId, STAGE, REPORT).map(s -> json.readValue(s.json(), ClassificationReport.class));
    }

    /**
     * The last finished run with its time, whether another is on its way, and when the models may be asked again.
     *
     * @throws ApiException {@code BOOK_NOT_FOUND} (404)
     */
    public Status status(BookId bookId) {
        ClassificationReport report = report(bookId).orElse(null);
        Instant completedAt = memo.createdAt(bookId, STAGE, REPORT).orElse(null);
        return new Status(report, completedAt, running(bookId), nextForceAt(bookId));
    }

    /**
     * Classifies the book again, reusing the stored answers whose inputs did not change; the model tags and
     * categories are replaced by the result, the owner's tags, categories and removals stay. Returns false when the
     * stage is queued or running already.
     *
     * @throws ApiException {@code BOOK_NOT_FOUND} (404)
     */
    public boolean rerun(BookId bookId) {
        books.requireExists(bookId);
        return processing.rerunStage(bookId, STAGE, false);
    }

    /**
     * Classifies the book again asking the models again: the stored answers are forgotten (the record of the last
     * finished run is kept until a new one finishes).
     *
     * @throws ApiException {@code BOOK_NOT_FOUND} (404), {@code CLASSIFICATION_BUSY} (409) while a run is queued or
     *                      running, {@code CLASSIFICATION_COOLDOWN} (429) within {@link #COOLDOWN} of the last forced run
     */
    public boolean rerunForced(BookId bookId) {
        books.requireExists(bookId);
        if (running(bookId)) {
            throw new ApiException(HttpStatus.CONFLICT, "CLASSIFICATION_BUSY",
                    "The book is being classified; wait for it to finish before asking the models again");
        }
        Instant next = nextForceAt(bookId);
        if (next != null) {
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "CLASSIFICATION_COOLDOWN",
                    "The models were asked again recently; try again after " + next);
        }
        boolean queued = processing.rerunStage(bookId, STAGE, true, Set.of(REPORT, FORCED));
        if (queued) {
            memo.markNow(bookId, STAGE, FORCED);
        }
        return queued;
    }

    private boolean running(BookId bookId) {
        return processing.view(bookId).stages().stream().filter(s -> s.stage().equals(STAGE))
                .anyMatch(s -> Set.of("PENDING", "RUNNING", "AWAITING_BATCH").contains(s.status()));
    }

    private Instant nextForceAt(BookId bookId) {
        return memo.createdAt(bookId, STAGE, FORCED).map(at -> at.plus(COOLDOWN)).filter(at -> at.isAfter(Instant.now()))
                .orElse(null);
    }
}
