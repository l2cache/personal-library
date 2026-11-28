package com.personallibrary.processing.internal;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import com.personallibrary.catalog.BookService;
import com.personallibrary.processing.Stage;
import com.personallibrary.processing.StageContext;
import com.personallibrary.processing.StageKey;
import com.personallibrary.processing.StageOutcome;
import com.personallibrary.processing.internal.PdfTextExtractor.PageText;
import com.personallibrary.storage.CacheDirectory;
import com.personallibrary.storage.PdfLocalCopy;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Extracts the text of every page into {@code book_page}, page by page, in one transaction that first removes any
 * earlier result (delete and rewrite), so an interrupted run leaves nothing behind and a repeated run is identical.
 * Memory is bounded by {@value #BATCH_PAGES} pages, however long the book is.
 *
 * <p>The text-layer rule is deterministic and local: a page "has text" with at least {@value #MIN_TEXT_CHARS}
 * non-whitespace characters; a book has no usable text layer when fewer than 5 % of its pages have text (and always
 * when none has). Pages are never sent to a model to decide this.
 */
@Component
class ExtractTextStage implements Stage {

    static final int BATCH_PAGES = 25;
    static final int MIN_TEXT_CHARS = 25;
    /** A book needs text on at least 1/{@value #MIN_TEXT_SHARE_DIVISOR} of its pages to have a text layer. */
    static final int MIN_TEXT_SHARE_DIVISOR = 20;

    private static final String INSERT_PAGE = """
            INSERT INTO book_page (book_id, page_no, text, char_start, char_end, header_token, footer_token)
            VALUES (?, ?, ?, ?, ?, ?, ?)""";

    private final BookService books;
    private final CacheDirectory cache;
    private final PdfTextExtractor extractor;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;

    ExtractTextStage(BookService books, CacheDirectory cache, PdfTextExtractor extractor, JdbcTemplate jdbc,
            PlatformTransactionManager transactionManager) {
        this.books = books;
        this.cache = cache;
        this.extractor = extractor;
        this.jdbc = jdbc;
        this.transaction = new TransactionTemplate(transactionManager);
    }

    @Override
    public StageKey key() {
        return StageKey.EXTRACT_TEXT;
    }

    @Override
    public StageOutcome runOnline(StageContext context) throws IOException {
        var book = books.get(context.bookId()).book();
        try (PdfLocalCopy copy = cache.openPdf(book.pdfBlobId())) {
            return transaction.execute(tx -> {
                try {
                    return write(book.id(), copy);
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            });
        } catch (UncheckedIOException e) {
            throw e.getCause();
        }
    }

    private StageOutcome write(UUID bookId, PdfLocalCopy copy) throws IOException {
        jdbc.update("DELETE FROM book_page WHERE book_id = ?", bookId);
        jdbc.update("DELETE FROM book_text WHERE book_id = ?", bookId);

        List<Object[]> batch = new ArrayList<>(BATCH_PAGES);
        long[] offset = {0};
        long[] chars = {0};
        int[] textPages = {0};
        int[] failed = {0};
        int pages = extractor.extract(copy.path(), page -> {
            long start = offset[0];
            long end = start + page.text().length();
            offset[0] = end + 1; // one newline joins consecutive pages
            chars[0] += page.text().length();
            textPages[0] += hasText(page) ? 1 : 0;
            failed[0] += page.failed() ? 1 : 0;
            batch.add(new Object[] {bookId, page.pageNo(), page.text(), start, end, page.headerToken(),
                    page.footerToken()});
            if (batch.size() >= BATCH_PAGES) {
                jdbc.batchUpdate(INSERT_PAGE, batch);
                batch.clear();
            }
        });
        if (!batch.isEmpty()) {
            jdbc.batchUpdate(INSERT_PAGE, batch);
        }
        boolean textLayer = hasTextLayer(textPages[0], pages);
        jdbc.update("""
                INSERT INTO book_text (book_id, extractor_version, page_count, char_count, text_pages, failed_pages,
                                       has_text_layer)
                VALUES (?, ?, ?, ?, ?, ?, ?)""", bookId, PdfTextExtractor.EXTRACTOR_VERSION, pages, chars[0],
                textPages[0], failed[0], textLayer);
        String failedNote = failed[0] > 0 ? String.format(Locale.ROOT, "; %d page(s) could not be read", failed[0])
                : "";
        if (!textLayer) {
            return StageOutcome.done(String.format(Locale.ROOT, "No text layer: %d of %d pages have text%s",
                    textPages[0], pages, failedNote));
        }
        return StageOutcome.done(String.format(Locale.ROOT, "%d pages, %,d characters%s", pages, chars[0],
                failedNote));
    }

    static boolean hasText(PageText page) {
        int count = 0;
        String text = page.text();
        for (int i = 0; i < text.length() && count < MIN_TEXT_CHARS; i++) {
            if (!Character.isWhitespace(text.charAt(i))) {
                count++;
            }
        }
        return count >= MIN_TEXT_CHARS;
    }

    /** The deterministic text-layer rule. */
    static boolean hasTextLayer(int textPages, int pages) {
        return textPages > 0 && (long) textPages * MIN_TEXT_SHARE_DIVISOR >= pages;
    }
}
