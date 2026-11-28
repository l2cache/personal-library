package com.personallibrary.processing.internal;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import com.personallibrary.catalog.Book;
import com.personallibrary.catalog.BookService;
import com.personallibrary.catalog.PageRange;
import com.personallibrary.processing.Stage;
import com.personallibrary.processing.StageContext;
import com.personallibrary.processing.StageKey;
import com.personallibrary.processing.StageOutcome;
import com.personallibrary.processing.TocLocation;
import com.personallibrary.processing.TocLocation.Candidate;
import com.personallibrary.processing.internal.TocPageScorer.Page;
import com.personallibrary.storage.CacheDirectory;
import com.personallibrary.storage.PdfLocalCopy;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.io.IOUtils;
import org.apache.pdfbox.io.RandomAccessReadBufferedFile;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.outline.PDDocumentOutline;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Locates the table of contents, in this order: the pages the owner gave at upload; the PDF outline when it has at
 * least {@value #MIN_OUTLINE_ENTRIES} top-level entries (the outline then is the contents, no pages); otherwise the
 * pages of the first and last {@value TocPageScorer#WINDOW} that {@link TocPageScorer} ranks best. The ranked
 * candidates and the {@code ambiguous} flag are stored with the result. The best run is the answer, unless the scorer
 * was not decisive: then {@link TocPageDecision} asks which of the candidate pages are contents pages, and its
 * accepted run is the answer.
 */
@Component
class TocLocateStage implements Stage {

    static final int MIN_OUTLINE_ENTRIES = 3;

    private static final Logger log = LoggerFactory.getLogger(TocLocateStage.class);

    private final BookService books;
    private final CacheDirectory cache;
    private final JdbcTemplate jdbc;
    private final TocPageDecision decision;

    TocLocateStage(BookService books, CacheDirectory cache, JdbcTemplate jdbc, TocPageDecision decision) {
        this.books = books;
        this.cache = cache;
        this.jdbc = jdbc;
        this.decision = decision;
    }

    @Override
    public StageKey key() {
        return StageKey.TOC_LOCATE;
    }

    @Override
    public Set<StageKey> after() {
        return Set.of(StageKey.EXTRACT_TEXT);
    }

    @Override
    public StageOutcome runOnline(StageContext context) throws IOException {
        Book book = books.get(context.bookId()).book();
        List<PageRange> user = PageRange.parse(book.tocPages());
        if (!user.isEmpty()) {
            return context.complete(jdbc -> {
                TocLocations.save(jdbc, book.bookId(), TocLocation.Source.USER, user, false, List.of(), null);
                return StageOutcome.done("Contents on the pages you gave: " + book.tocPages());
            });
        }
        int outline = outlineEntries(book);
        if (outline >= MIN_OUTLINE_ENTRIES) {
            return context.complete(jdbc -> {
                TocLocations.save(jdbc, book.bookId(), TocLocation.Source.OUTLINE, List.of(), false, List.of(), null);
                return StageOutcome.done(outline + " entries in the PDF outline");
            });
        }
        var result = TocPageScorer.score(pagesToScan(book, context));
        if (result.ranked().isEmpty()) {
            return context.complete(jdbc -> {
                TocLocations.save(jdbc, book.bookId(), TocLocation.Source.NONE, List.of(), false, List.of(), null);
                return StageOutcome.done("No contents pages found");
            });
        }
        Candidate best = result.best();
        // Only an ambiguous result is put to the decision; the scorer's best run stays when it accepts no page.
        var chosen = result.ambiguous() ? decision.choose(context, book.bookId(), result.ranked())
                : java.util.Optional.<TocPageDecision.Chosen>empty();
        PageRange range = chosen.map(TocPageDecision.Chosen::range).orElse(new PageRange(best.fromPage(), best.toPage()));
        java.util.UUID decisionCall = chosen.map(TocPageDecision.Chosen::callId).orElse(null);
        return context.complete(jdbc -> {
            TocLocations.save(jdbc, book.bookId(), TocLocation.Source.SCORED, List.of(range), result.ambiguous(),
                    result.ranked(), decisionCall);
            return StageOutcome.done(String.format(Locale.ROOT, "Contents on PDF pages %s (score %.2f%s)",
                    range.from() == range.to() ? range.from() : range.from() + "-" + range.to(), best.score(),
                    chosen.isPresent() ? ", chosen by a decision among candidates"
                            : result.ambiguous() ? ", not decisive" : ""));
        });
    }

    /** Top-level entries of the PDF outline; 0 when there is none or it cannot be read. */
    private int outlineEntries(Book book) throws IOException {
        try (PdfLocalCopy copy = cache.openPdf(book.pdfBlobId());
                PDDocument document = Loader.loadPDF(new RandomAccessReadBufferedFile(copy.path().toFile()), "", null,
                        null, IOUtils.createTempFileOnlyStreamCache())) {
            PDDocumentOutline outline = document.getDocumentCatalog().getDocumentOutline();
            if (outline == null) {
                return 0;
            }
            int count = 0;
            for (PDOutlineItem ignored : outline.children()) {
                count++;
            }
            return count;
        } catch (RuntimeException | StackOverflowError e) {
            log.warn("The outline of book {} could not be read: {}", book.id(), e.toString());
            return 0;
        }
    }

    /** The stored text of the first and last pages of the book (all pages of a short book). */
    private List<Page> pagesToScan(Book book, StageContext context) {
        context.checkActive();
        int window = TocPageScorer.WINDOW;
        int pages = book.pageCount();
        List<Page> result = new ArrayList<>();
        jdbc.query("""
                SELECT page_no, text FROM book_page_active WHERE book_id = ? AND (page_no <= ? OR page_no > ?)
                ORDER BY page_no""", rs -> {
                    result.add(new Page(rs.getInt(1), rs.getString(2)));
                }, book.id(), window, pages - window);
        return result;
    }
}
