package com.personallibrary.processing;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

import com.personallibrary.catalog.BookService;
import com.personallibrary.processing.internal.GlyphAlignment;
import com.personallibrary.processing.internal.PageFurniture;
import com.personallibrary.processing.internal.PdfTextExtractor;
import com.personallibrary.shared.BookId;
import com.personallibrary.storage.CacheDirectory;
import com.personallibrary.storage.PdfLocalCopy;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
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
     * The version of the algorithm (alignment, thresholds, merging). Whoever stores its results keeps this number with
     * them and computes again when it differs; raise it with every change that can change a result.
     */
    public static final int ALGORITHM_VERSION = 2;

    /** Most characters of one range the endpoint accepts, and most pages a range may span. */
    public static final long MAX_RANGE_CHARS = 200_000;
    public static final int MAX_RANGE_PAGES = 40;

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
        NOT_ALIGNED,
        /** The PDF could not be opened or parsed (damaged file, or its copy could not be made). */
        PDF_UNREADABLE
    }

    /**
     * @param pages   the pages with rectangles, in page order; empty unless {@code outcome} is {@code LOCATED}
     * @param partial some page of the range was left out because its characters could not be matched to glyphs
     */
    public record Located(Outcome outcome, List<HighlightPage> pages, boolean partial) {
        public static Located of(Outcome outcome) {
            return new Located(outcome, List.of(), false);
        }
    }

    /** A range {@code [start, end)} of code points of the book's text. */
    public record Range(long start, long end) {
    }

    /** The whole text of the book's active generation, and the page furniture lines in it as absolute ranges. */
    public record ActiveText(long generation, String text, List<long[]> furniture) {
    }

    /**
     * A stretch of the book's text as it is stored (page furniture included) and the lines of it that are page furniture
     * (running headers and footers that chunks and passages leave out), as absolute {@code [start, end)} ranges.
     */
    public record BookSlice(String text, List<long[]> furniture) {
    }

    /** Less than this share of the visible characters of a range on a page found a glyph: the page is left out. */
    static final double MIN_QUALITY = 0.9;

    private static final Logger log = LoggerFactory.getLogger(HighlightService.class);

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
        Optional<Long> generation = activeGeneration(bookId);
        if (generation.isEmpty()) {
            return Optional.empty();
        }
        List<PageRow> rows = pages(bookId, generation.get(), 0, Long.MAX_VALUE);
        StringBuilder text = new StringBuilder();
        List<long[]> furniture = new ArrayList<>();
        for (PageRow page : rows) {
            if (text.length() > 0 || page.pageNo() > rows.get(0).pageNo()) {
                text.append('\n');
            }
            text.append(page.text());
            furniture.addAll(PageFurniture.find(page.text(), page.label() == null ? "" : page.label(), page.start()));
        }
        return Optional.of(new ActiveText(generation.get(), text.toString(), List.copyOf(furniture)));
    }

    private record PageRow(int pageNo, String text, String label, long start, long end) {
    }

    private List<PageRow> pages(UUID bookId, long generation, long start, long end) {
        return jdbc.sql("""
                SELECT page_no, text, printed_label, char_start, char_end FROM book_page
                WHERE book_id = :id AND generation = :g AND char_end >= :start AND char_start < :end
                ORDER BY page_no""").param("id", bookId).param("g", generation).param("start", start)
                .param("end", end)
                .query((rs, n) -> new PageRow(rs.getInt(1), rs.getString(2), rs.getString(3), rs.getLong(4),
                        rs.getLong(5))).list();
    }

    private boolean isActive(UUID bookId, long generation) {
        return Boolean.TRUE.equals(jdbc.sql(
                "SELECT EXISTS (SELECT 1 FROM book_text WHERE book_id = :id AND generation = :g)")
                .param("id", bookId).param("g", generation).query(Boolean.class).single());
    }

    /**
     * The text of {@code [start, end)} of the active generation {@code generation} as it is stored, with the furniture
     * lines of the pages it touches. Empty when the generation is not the active one or the range lies outside the text.
     */
    public Optional<BookSlice> slice(UUID bookId, long generation, long start, long end) {
        if (start < 0 || end <= start || end - start > MAX_RANGE_CHARS || !isActive(bookId, generation)) {
            return Optional.empty();
        }
        StringBuilder text = new StringBuilder();
        List<long[]> furniture = new ArrayList<>();
        long position = start;
        for (PageRow page : pages(bookId, generation, start, end)) {
            if (position < page.start() && position == page.start() - 1) {
                text.append('\n'); // pages are joined by one newline
                position++;
            }
            if (position < page.start() || position >= end) {
                continue;
            }
            int cps = page.text().codePointCount(0, page.text().length());
            long from = position - page.start();
            long to = Math.min(end - page.start(), cps);
            if (to > from) {
                text.append(page.text(), page.text().offsetByCodePoints(0, (int) from),
                        page.text().offsetByCodePoints(0, (int) to));
                position = page.start() + to;
            }
            for (long[] line : PageFurniture.find(page.text(), page.label() == null ? "" : page.label(),
                    page.start())) {
                if (line[1] > start && line[0] < end) {
                    furniture.add(line);
                }
            }
            if (position < end && to == cps && position == page.end()) {
                // the newline after the page is consumed when the next page starts
                continue;
            }
        }
        return position == end ? Optional.of(new BookSlice(text.toString(), List.copyOf(furniture)))
                : Optional.empty();
    }

    /**
     * The rectangles of the characters {@code [charStart, charEnd)} (code points of the book's text) of generation
     * {@code generation}, page by page. A range over a page break gives rectangles on both pages.
     *
     * @throws com.personallibrary.shared.ApiException {@code BOOK_NOT_FOUND}
     */
    public Located rectangles(UUID bookId, long generation, long charStart, long charEnd) {
        return rectangles(bookId, generation, List.of(new Range(charStart, charEnd))).get(0);
    }

    /**
     * The rectangles of several ranges of one book, opening the PDF once. The result has one entry per range, in order.
     * Page furniture inside a range is not marked; a page whose characters of the range cannot be matched to glyphs
     * (a figure page, a changed PDF) is left out and the result is {@code partial}.
     */
    public List<Located> rectangles(UUID bookId, long generation, List<Range> ranges) {
        var book = books.get(new BookId(bookId)).book();
        List<Located> result = new ArrayList<>();
        if (!isActive(bookId, generation)) {
            ranges.forEach(r -> result.add(Located.of(Outcome.TEXT_CHANGED)));
            return result;
        }
        Map<Integer, PageRow> needed = new TreeMap<>();
        List<List<PageRow>> perRange = new ArrayList<>();
        for (Range range : ranges) {
            List<PageRow> rows = range.end() <= range.start() || range.start() < 0 ? List.of()
                    : pages(bookId, generation, range.start(), range.end()).stream()
                            .filter(p -> p.start() < range.end()).toList();
            perRange.add(rows);
            rows.forEach(p -> needed.put(p.pageNo(), p));
        }
        Map<Integer, GlyphAlignment> alignments = new HashMap<>();
        if (!needed.isEmpty()) {
            Map<Integer, PdfTextExtractor.PageGeometry> geometry = new TreeMap<>();
            try (PdfLocalCopy copy = cache.openPdf(book.pdfBlobId())) {
                extractor.geometry(copy.path(), needed.keySet()).forEach(g -> geometry.put(g.pageNo(), g));
            } catch (IOException | RuntimeException e) {
                log.warn("The PDF of book {} could not be read for a highlight: {}", bookId, e.toString());
                ranges.forEach(r -> result.add(Located.of(Outcome.PDF_UNREADABLE)));
                return result;
            }
            for (PageRow row : needed.values()) {
                PdfTextExtractor.PageGeometry page = geometry.get(row.pageNo());
                if (page != null) {
                    // the stored text is what the range is counted in; the glyphs only have to draw it
                    alignments.put(row.pageNo(), GlyphAlignment.of(new PdfTextExtractor.PageGeometry(page.pageNo(),
                            row.text(), page.width(), page.height(), page.glyphs())));
                }
            }
        }
        for (int i = 0; i < ranges.size(); i++) {
            result.add(locate(ranges.get(i), perRange.get(i), alignments));
        }
        return result;
    }

    private Located locate(Range range, List<PageRow> rows, Map<Integer, GlyphAlignment> alignments) {
        if (rows.isEmpty()) {
            return Located.of(Outcome.NOT_ALIGNED);
        }
        if (rows.size() > MAX_RANGE_PAGES) {
            return Located.of(Outcome.NOT_ALIGNED);
        }
        List<HighlightPage> pages = new ArrayList<>();
        boolean partial = false;
        for (PageRow row : rows) {
            GlyphAlignment alignment = alignments.get(row.pageNo());
            int count = row.text().codePointCount(0, row.text().length());
            int from = (int) Math.max(0, Math.min(count, range.start() - row.start()));
            int to = (int) Math.max(0, Math.min(count, range.end() - row.start()));
            if (to <= from) {
                continue;
            }
            // the range on this page, without the furniture lines that stand in it
            List<int[]> pieces = new ArrayList<>();
            int cursor = from;
            for (long[] line : PageFurniture.find(row.text(), row.label() == null ? "" : row.label(), row.start())) {
                int lineFrom = (int) Math.max(from, line[0] - row.start());
                int lineTo = (int) Math.min(to, line[1] - row.start());
                if (lineTo > lineFrom) {
                    if (lineFrom > cursor) {
                        pieces.add(new int[] {cursor, lineFrom});
                    }
                    cursor = Math.max(cursor, lineTo);
                }
            }
            if (cursor < to) {
                pieces.add(new int[] {cursor, to});
            }
            List<HighlightRect> rects = new ArrayList<>();
            boolean dropped = false;
            for (int[] piece : pieces) {
                if (alignment == null || !alignment.usable(piece[0], piece[1], MIN_QUALITY)) {
                    // a piece without visible characters is nothing to mark; any other that fails is a hole
                    dropped |= alignment == null || hasVisible(row.text(), piece[0], piece[1]);
                    continue;
                }
                alignment.rectangles(piece[0], piece[1])
                        .forEach(r -> rects.add(new HighlightRect(r.x(), r.y(), r.width(), r.height())));
            }
            if (dropped) {
                partial = true;
            }
            if (!rects.isEmpty()) {
                pages.add(new HighlightPage(row.pageNo(), List.copyOf(rects)));
            }
        }
        return pages.isEmpty() ? Located.of(Outcome.NOT_ALIGNED)
                : new Located(Outcome.LOCATED, List.copyOf(pages), partial);
    }

    private static boolean hasVisible(String text, int from, int to) {
        int[] cps = text.codePoints().toArray();
        for (int i = from; i < Math.min(to, cps.length); i++) {
            if (!Character.isWhitespace(cps[i]) && !Character.isSpaceChar(cps[i])) {
                return true;
            }
        }
        return false;
    }

    /** Distinct pages a set of ranges touches; used to bound a request. */
    public int pageCount(UUID bookId, long generation, long start, long end) {
        Set<Integer> pages = new HashSet<>();
        pages(bookId, generation, start, end).forEach(p -> pages.add(p.pageNo()));
        return pages.size();
    }
}
