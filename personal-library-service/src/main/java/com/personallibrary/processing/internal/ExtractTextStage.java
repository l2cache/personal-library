package com.personallibrary.processing.internal;

import java.io.IOException;
import java.sql.Array;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import com.personallibrary.catalog.BookService;
import com.personallibrary.processing.Stage;
import com.personallibrary.processing.StageContext;
import com.personallibrary.processing.StageKey;
import com.personallibrary.processing.StageOutcome;
import com.personallibrary.processing.internal.PdfTextExtractor.PageText;
import com.personallibrary.shared.BookId;
import com.personallibrary.storage.CacheDirectory;
import com.personallibrary.storage.PdfLocalCopy;

import org.springframework.jdbc.core.BatchPreparedStatementSetter;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Extracts the text of every page into {@code book_page}, page by page, as a new <i>generation</i>.
 *
 * <p>Pages are written in bounded transactions of {@value #BATCH_PAGES} pages ({@link StageContext#fenced}) under a
 * fresh generation number that no reader looks at. One final transaction ({@link StageContext#complete}) points
 * {@code book_text} at the new generation and finishes the job, so readers see the old text or the whole new text,
 * never part of it, and no transaction is open for longer than one batch. Generations that are not active (left by a
 * cancelled or failed run, or replaced) are deleted. Memory is bounded by one batch however long the book is.
 *
 * <p><b>Offsets.</b> {@code char_start}/{@code char_end} count Unicode code points, the unit of PostgreSQL's
 * {@code substr} and {@code char_length}; see {@code documentation/processing/text-extraction.md}.
 *
 * <p><b>Failure.</b> Only a page PDFBox cannot parse counts as a failed page. When more than
 * {@value #MAX_FAILED_PERCENT} % of the pages (and more than {@value #MIN_FAILED_PAGES}) failed, the stage fails
 * instead of storing a hollow book.
 *
 * <p><b>Text layer.</b> A page "has text" with at least {@value #MIN_TEXT_CHARS} non-whitespace characters. A book has a
 * text layer when at least 1/{@value #MIN_TEXT_SHARE_DIVISOR} of its <i>body</i> pages have text; the body is every
 * page except the first and last {@value #MATTER_PAGES} (front and back matter) when the book has more than
 * {@value #MIN_BODY_BOOK_PAGES} pages, otherwise all pages. A scan with a few typeset front-matter pages is therefore
 * still flagged.
 */
@Component
class ExtractTextStage implements Stage {

    static final int BATCH_PAGES = 25;
    static final int MIN_TEXT_CHARS = 25;
    /** A book needs text on at least 1/{@value #MIN_TEXT_SHARE_DIVISOR} of its body pages to have a text layer. */
    static final int MIN_TEXT_SHARE_DIVISOR = 20;
    static final int MATTER_PAGES = 12;
    static final int MIN_BODY_BOOK_PAGES = 4 * MATTER_PAGES;
    static final int MAX_FAILED_PERCENT = 10;
    static final int MIN_FAILED_PAGES = 2;

    private static final String INSERT_PAGE = """
            INSERT INTO book_page (book_id, generation, page_no, text, char_start, char_end, header_tokens,
                                   footer_tokens)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?)""";

    private final BookService books;
    private final CacheDirectory cache;
    private final PdfTextExtractor extractor;
    private final JdbcTemplate jdbc;
    private final org.springframework.beans.factory.ObjectProvider<StageRegistry> registry;

    ExtractTextStage(BookService books, CacheDirectory cache, PdfTextExtractor extractor, JdbcTemplate jdbc,
            org.springframework.beans.factory.ObjectProvider<StageRegistry> registry) {
        this.registry = registry;
        this.books = books;
        this.cache = cache;
        this.extractor = extractor;
        this.jdbc = jdbc;
    }

    @Override
    public StageKey key() {
        return StageKey.EXTRACT_TEXT;
    }

    @Override
    public int version() {
        return PdfTextExtractor.OUTPUT_VERSION;
    }

    private record Row(PageText page, long start, long end) {
    }

    /** Running totals of one extraction. */
    private static final class Totals {
        long offset;
        long chars;
        int pages;
        int textPages;
        int bodyPages;
        int bodyTextPages;
        int failed;
    }

    @Override
    public StageOutcome runOnline(StageContext context) throws IOException {
        var book = books.get(context.bookId()).book();
        BookId bookId = context.bookId();
        long generation = context.fenced(t -> {
            // Whatever an earlier cancelled or failed run left behind is not an active generation: remove it.
            t.update("""
                    DELETE FROM book_page WHERE book_id = ?
                      AND generation NOT IN (SELECT generation FROM book_text WHERE book_id = ?)""", bookId.value(),
                    bookId.value());
            return t.queryForObject("SELECT nextval('book_text_generation_seq')", Long.class);
        });
        int pageCount = book.pageCount();
        Totals totals = new Totals();
        List<Row> batch = new ArrayList<>(BATCH_PAGES);
        try (PdfLocalCopy copy = cache.openPdf(book.pdfBlobId())) {
            var summary = extractor.extract(copy.path(), context::checkActive, page -> {
                long start = totals.offset;
                long end = start + page.text().codePointCount(0, page.text().length());
                totals.offset = end + 1; // one newline joins consecutive pages
                totals.chars += end - start;
                totals.pages++;
                boolean text = hasText(page);
                boolean body = isBody(page.pageNo(), pageCount);
                totals.textPages += text ? 1 : 0;
                totals.bodyPages += body ? 1 : 0;
                totals.bodyTextPages += body && text ? 1 : 0;
                totals.failed += page.failed() ? 1 : 0;
                if (tooManyFailures(totals.failed, totals.pages)) {
                    throw new IOException(String.format(Locale.ROOT,
                            "%d of %d pages could not be parsed; the file is damaged or unsupported", totals.failed,
                            totals.pages));
                }
                batch.add(new Row(page, start, end));
                if (batch.size() >= BATCH_PAGES) {
                    flush(context, generation, batch);
                }
            });
            flush(context, generation, batch);
            if (tooManyFailures(summary.failedPages(), summary.pages())) {
                throw new IOException(String.format(Locale.ROOT, "%d of %d pages could not be parsed; first: %s",
                        summary.failedPages(), summary.pages(), summary.failureSamples()));
            }
        }
        boolean textLayer = hasTextLayer(totals.bodyTextPages, totals.bodyPages);
        String failedNote = totals.failed > 0
                ? String.format(Locale.ROOT, "; %d page(s) could not be read", totals.failed) : "";
        StageOutcome outcome = StageOutcome.done(textLayer
                ? String.format(Locale.ROOT, "%d pages, %,d characters%s", totals.pages, totals.chars, failedNote)
                : String.format(Locale.ROOT, "No text layer: %d of %d pages have text%s", totals.textPages,
                        totals.pages, failedNote));
        return context.complete(t -> {
            t.update("""
                    INSERT INTO book_text (book_id, generation, extractor_version, page_count, char_count, text_pages,
                                           failed_pages, has_text_layer, label_source, extracted_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, NULL, now())
                    ON CONFLICT (book_id) DO UPDATE SET generation = EXCLUDED.generation,
                        extractor_version = EXCLUDED.extractor_version, page_count = EXCLUDED.page_count,
                        char_count = EXCLUDED.char_count, text_pages = EXCLUDED.text_pages,
                        failed_pages = EXCLUDED.failed_pages, has_text_layer = EXCLUDED.has_text_layer,
                        label_source = NULL, extracted_at = now()""", bookId.value(), generation,
                    PdfTextExtractor.EXTRACTOR_VERSION, totals.pages, totals.chars, totals.textPages, totals.failed,
                    textLayer);
            t.update("DELETE FROM book_page WHERE book_id = ? AND generation <> ?", bookId.value(), generation);
            // The text is a new generation: what was computed from the old one (labels, contents, sections) is
            // stale, so every stage behind this one runs again. Their stored model answers are reused when the
            // text they were given is unchanged.
            JobRepository.requeue(t, bookId, registry.getObject().dependents(StageKey.EXTRACT_TEXT));
            return outcome;
        });
    }

    private void flush(StageContext context, long generation, List<Row> batch) {
        if (batch.isEmpty()) {
            return;
        }
        List<Row> rows = List.copyOf(batch);
        batch.clear();
        context.fenced(t -> {
            t.batchUpdate(INSERT_PAGE, new BatchPreparedStatementSetter() {
                @Override
                public void setValues(PreparedStatement ps, int i) throws SQLException {
                    Row row = rows.get(i);
                    ps.setObject(1, context.bookId().value());
                    ps.setLong(2, generation);
                    ps.setInt(3, row.page().pageNo());
                    ps.setString(4, row.page().text());
                    ps.setLong(5, row.start());
                    ps.setLong(6, row.end());
                    ps.setArray(7, strings(ps, row.page().headerTokens()));
                    ps.setArray(8, strings(ps, row.page().footerTokens()));
                }

                @Override
                public int getBatchSize() {
                    return rows.size();
                }
            });
            return null;
        });
}

    private static Array strings(PreparedStatement ps, List<String> values) throws SQLException {
        return ps.getConnection().createArrayOf("text", values.toArray());
    }

    /** Whether so many pages failed that the stored book would be hollow. */
    static boolean tooManyFailures(int failed, int pages) {
        return failed > MIN_FAILED_PAGES && (long) failed * 100 > (long) MAX_FAILED_PERCENT * Math.max(pages, 1);
    }

    /** Whether the page belongs to the body (not front or back matter) for the text-layer rule. */
    static boolean isBody(int pageNo, int pageCount) {
        return pageCount <= MIN_BODY_BOOK_PAGES || (pageNo > MATTER_PAGES && pageNo <= pageCount - MATTER_PAGES);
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

    /** The deterministic text-layer rule over the body pages. */
    static boolean hasTextLayer(int bodyTextPages, int bodyPages) {
        return bodyTextPages > 0 && (long) bodyTextPages * MIN_TEXT_SHARE_DIVISOR >= bodyPages;
    }
}
