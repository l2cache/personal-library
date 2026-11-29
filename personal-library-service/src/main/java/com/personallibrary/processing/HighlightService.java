package com.personallibrary.processing;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;

import com.personallibrary.catalog.BookService;
import com.personallibrary.processing.internal.GlyphAlignment;
import com.personallibrary.processing.internal.PdfTextExtractor;
import com.personallibrary.shared.BookId;
import com.personallibrary.storage.CacheDirectory;
import com.personallibrary.storage.PdfLocalCopy;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * Where a stretch of a book's text is drawn: rectangles on the pages that hold it. It re-extracts the affected pages
 * from the PDF (materialised from PostgreSQL when the cache lacks it) with the code that extracted the stored text, so
 * a character offset of {@code book_page} is matched to its glyph; see {@code documentation/processing/highlight.md}.
 */
@Service
public class HighlightService {

    /**
     * A rectangle as fractions (0..1) of the page crop box as displayed: the page's own rotation applied, origin at the
     * top-left corner, x to the right and y downwards.
     */
    public record HighlightRect(double x, double y, double width, double height) {
    }

    /** The rectangles of one page, in reading order, one per visual line. */
    public record HighlightPage(int page, List<HighlightRect> rects) {
    }

    /** Why a range was or was not located. */
    public enum Outcome {
        /** Rectangles were computed. */
        LOCATED,
        /** The book's text is not the generation asked about (it was extracted again), or it has none. */
        TEXT_CHANGED,
        /** The range lies outside the text, or too little of it could be matched to the glyphs of the pages. */
        NOT_ALIGNED
    }

    /** @param pages the pages with rectangles, in page order; empty unless {@code outcome} is {@code LOCATED} */
    public record Located(Outcome outcome, List<HighlightPage> pages) {
        public static Located of(Outcome outcome) {
            return new Located(outcome, List.of());
        }
    }

    /** The whole text of the book's active generation. */
    public record ActiveText(long generation, String text) {
    }

    /** Less than this share of a page's characters matched to glyphs: the stored text is not what the PDF draws. */
    static final double MIN_QUALITY = 0.9;

    private final JdbcClient jdbc;
    private final BookService books;
    private final CacheDirectory cache;
    private final PdfTextExtractor extractor;

    HighlightService(JdbcClient jdbc, BookService books, CacheDirectory cache, PdfTextExtractor extractor) {
        this.jdbc = jdbc;
        this.books = books;
        this.cache = cache;
        this.extractor = extractor;
    }

    /** The active text generation of the book; empty when it has no text. */
    public Optional<Long> activeGeneration(UUID bookId) {
        return jdbc.sql("SELECT generation FROM book_text WHERE book_id = :id").param("id", bookId)
                .query(Long.class).optional();
    }

    /** The text of the active generation of the book (its pages joined by one newline); empty when it has none. */
    public Optional<ActiveText> activeText(UUID bookId) {
        return jdbc.sql("""
                SELECT t.generation, coalesce(string_agg(p.text, E'\\n' ORDER BY p.page_no), '')
                FROM book_text t JOIN book_page p ON p.book_id = t.book_id AND p.generation = t.generation
                WHERE t.book_id = :id GROUP BY t.generation""").param("id", bookId)
                .query((rs, n) -> new ActiveText(rs.getLong(1), rs.getString(2))).optional();
    }

    /**
     * The rectangles of the characters {@code [charStart, charEnd)} (code points of the book's text) of generation
     * {@code generation}, page by page. A range over a page break gives rectangles on both pages.
     *
     * @throws com.personallibrary.shared.ApiException {@code BOOK_NOT_FOUND}
     * @throws UncheckedIOException the PDF could not be read (nothing is known about the range then)
     */
    public Located rectangles(UUID bookId, long generation, long charStart, long charEnd) {
        record PageRow(int pageNo, String text, long start) {
        }
        var book = books.get(new BookId(bookId)).book();
        if (charEnd <= charStart || charStart < 0) {
            return Located.of(Outcome.NOT_ALIGNED);
        }
        boolean active = Boolean.TRUE.equals(jdbc.sql(
                "SELECT EXISTS (SELECT 1 FROM book_text WHERE book_id = :id AND generation = :g)")
                .param("id", bookId).param("g", generation).query(Boolean.class).single());
        if (!active) {
            return Located.of(Outcome.TEXT_CHANGED);
        }
        List<PageRow> rows = jdbc.sql("""
                SELECT page_no, text, char_start FROM book_page
                WHERE book_id = :id AND generation = :g AND char_end >= :start AND char_start < :end
                ORDER BY page_no""").param("id", bookId).param("g", generation).param("start", charStart)
                .param("end", charEnd)
                .query((rs, n) -> new PageRow(rs.getInt(1), rs.getString(2), rs.getLong(3))).list();
        if (rows.isEmpty()) {
            return Located.of(Outcome.NOT_ALIGNED);
        }
        Map<Integer, PdfTextExtractor.PageGeometry> geometry = new TreeMap<>();
        try (PdfLocalCopy copy = cache.openPdf(book.pdfBlobId())) {
            extractor.geometry(copy.path(), rows.stream().map(PageRow::pageNo).collect(
                    java.util.stream.Collectors.toSet())).forEach(g -> geometry.put(g.pageNo(), g));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        List<HighlightPage> pages = new ArrayList<>();
        for (PageRow row : rows) {
            PdfTextExtractor.PageGeometry page = geometry.get(row.pageNo());
            if (page == null) {
                return Located.of(Outcome.NOT_ALIGNED);
            }
            // the stored text is what the range is counted in; the glyphs only have to draw it
            GlyphAlignment alignment = GlyphAlignment.of(new PdfTextExtractor.PageGeometry(page.pageNo(), row.text(),
                    page.width(), page.height(), page.glyphs()));
            if (alignment.quality() < MIN_QUALITY) {
                return Located.of(Outcome.NOT_ALIGNED);
            }
            int count = alignment.codePointCount();
            int from = (int) Math.max(0, Math.min(count, charStart - row.start()));
            int to = (int) Math.max(0, Math.min(count, charEnd - row.start()));
            List<HighlightRect> rects = alignment.rectangles(from, to).stream()
                    .map(r -> new HighlightRect(r.x(), r.y(), r.width(), r.height())).toList();
            if (!rects.isEmpty()) {
                pages.add(new HighlightPage(row.pageNo(), rects));
            }
        }
        return pages.isEmpty() ? Located.of(Outcome.NOT_ALIGNED) : new Located(Outcome.LOCATED, List.copyOf(pages));
    }
}
