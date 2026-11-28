package com.personallibrary.knowledge;

import java.util.Optional;

import com.personallibrary.catalog.BookService;
import com.personallibrary.processing.ProcessingService;
import com.personallibrary.processing.StageKey;
import com.personallibrary.processing.StageMemo;
import com.personallibrary.shared.BookId;

import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

/** What the owner can ask of the classification of a book: why it came out as it did, and to do it again. */
@Service
public class ClassificationService {

    /** The pipeline stage that classifies a book. */
    public static final StageKey STAGE = new StageKey("CLASSIFY");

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
     * @throws com.personallibrary.shared.ApiException {@code BOOK_NOT_FOUND} (404)
     */
    public Optional<ClassificationReport> report(BookId bookId) {
        books.requireExists(bookId);
        return memo.latest(bookId, STAGE, "REPORT").map(s -> json.readValue(s.json(), ClassificationReport.class));
    }

    /**
     * Classifies the book again, asking the models again instead of reusing their stored answers. The model tags and
     * categories it assigned before are replaced by the new result; the owner's tags, categories and removals stay.
     * Returns false when the stage is running or waiting already.
     *
     * @throws com.personallibrary.shared.ApiException {@code BOOK_NOT_FOUND} (404)
     */
    public boolean rerun(BookId bookId) {
        return processing.rerunStage(bookId, STAGE, true);
    }
}
