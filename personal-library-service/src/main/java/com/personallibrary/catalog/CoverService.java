package com.personallibrary.catalog;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.UUID;

import com.personallibrary.catalog.LocalExtraction.Image;
import com.personallibrary.shared.BookId;
import com.personallibrary.storage.CacheDirectory;
import com.personallibrary.storage.PdfLocalCopy;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.PlatformTransactionManager;

/** Creates the cover of a book that has none (a book catalogued before covers existed, or whose page 1 failed once). */
@Service
public class CoverService {

    /** What {@link #ensureCover} did. */
    public enum Result {
        /** The book already had a cover; nothing was done. */
        PRESENT,
        /** A cover and thumbnail were rendered from page 1 and stored. */
        CREATED,
        /** Page 1 could not be rendered; the book stays without a cover. */
        UNAVAILABLE
    }

    private final BookService books;
    private final CacheDirectory cache;
    private final PdfExtractor extractor;
    private final JdbcClient jdbc;
    private final ApplicationEventPublisher events;
    private final TransactionTemplate transaction;

    CoverService(BookService books, CacheDirectory cache, PdfExtractor extractor, JdbcClient jdbc,
            ApplicationEventPublisher events, PlatformTransactionManager transactionManager) {
        this.books = books;
        this.cache = cache;
        this.extractor = extractor;
        this.jdbc = jdbc;
        this.events = events;
        this.transaction = new TransactionTemplate(transactionManager);
    }

    /**
     * Renders and stores the cover of a book without one. The rendering runs with no transaction; the images are
     * written in a short one that also refreshes the grid card.
     *
     * @throws com.personallibrary.shared.ApiException {@code BOOK_NOT_FOUND} (404)
     */
    public Result ensureCover(BookId id) {
        if (hasCover(id)) {
            return Result.PRESENT;
        }
        PdfExtractor.Covers covers;
        try (PdfLocalCopy copy = cache.openPdf(books.get(id).book().pdfBlobId())) {
            covers = extractor.renderCovers(copy.path());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        if (covers.cover() == null || covers.thumbnail() == null) {
            return Result.UNAVAILABLE;
        }
        transaction.executeWithoutResult(status -> {
            insert(id, "COVER", covers.cover());
            insert(id, "THUMB", covers.thumbnail());
            events.publishEvent(new BookMetadataChanged(id));
        });
        return Result.CREATED;
    }

    private boolean hasCover(BookId id) {
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM book_image WHERE book_id = :id AND kind = 'COVER')")
                .param("id", id.value()).query(Boolean.class).single();
    }

    private void insert(BookId id, String kind, Image image) {
        jdbc.sql("""
                INSERT INTO book_image (id, book_id, kind, media_type, width, height, bytes)
                VALUES (:id, :book, :kind, :type, :width, :height, :data)
                ON CONFLICT (book_id, kind) DO NOTHING""")
                .param("id", UUID.randomUUID()).param("book", id.value()).param("kind", kind)
                .param("type", image.contentType()).param("width", image.width()).param("height", image.height())
                .param("data", image.data()).update();
    }
}
