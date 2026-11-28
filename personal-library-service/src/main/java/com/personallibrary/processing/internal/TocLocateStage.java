package com.personallibrary.processing.internal;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

import com.personallibrary.catalog.Book;
import com.personallibrary.catalog.BookService;
import com.personallibrary.catalog.PageRange;
import com.personallibrary.processing.Stage;
import com.personallibrary.processing.StageCancelledException;
import com.personallibrary.processing.StageContext;
import com.personallibrary.processing.StageKey;
import com.personallibrary.processing.StageOutcome;
import com.personallibrary.processing.TocLocation;
import com.personallibrary.processing.TocLocation.Candidate;
import com.personallibrary.processing.internal.TocPageScorer.Page;
import com.personallibrary.shared.ApiException;
import com.personallibrary.storage.CacheDirectory;
import com.personallibrary.storage.PdfLocalCopy;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Locates the table of contents, in this order: the pages the owner gave at upload; the pages of the first and last
 * {@value TocPageScorer#WINDOW} that {@link TocPageScorer} ranks best; the PDF outline when no page looks like a
 * contents page and the outline has at least {@value #MIN_OUTLINE_ENTRIES} top-level entries (the outline then is the
 * contents, no pages). The ranked candidates and the {@code ambiguous} flag are stored with the result. A coarse
 * outline (fewer than {@value #RICH_OUTLINE_ENTRIES} entries in all) does not suppress a printed contents: both are
 * kept as candidates for {@code SECTION_MAP} to compare, and a rich outline needs no model call. The best run is the
 * answer, unless the scorer was not decisive: then {@link TocPageDecision} asks which of the candidate pages are
 * contents pages, and its accepted run is the answer. When that decision fails the scorer's best run stays and the
 * summary says so.
 *
 * <p>Version 2: the tie-break and the coarse-outline rule reach the books located before them.
 */
@Component
class TocLocateStage implements Stage {

    static final int MIN_OUTLINE_ENTRIES = 3;
    /** An outline with at least this many entries (all levels) is the contents; a smaller one is only a candidate. */
    static final int RICH_OUTLINE_ENTRIES = 12;

    private static final Logger log = LoggerFactory.getLogger(TocLocateStage.class);

    private final BookService books;
    private final CacheDirectory cache;
    private final JdbcTemplate jdbc;
    private final TocPageDecision decision;
    private final PdfStructure structure;

    TocLocateStage(BookService books, CacheDirectory cache, JdbcTemplate jdbc, TocPageDecision decision,
            PdfStructure structure) {
        this.structure = structure;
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
    public int version() {
        return 2;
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
        List<PdfStructure.OutlineEntry> outline = outline(book);
        long outlineTop = PdfStructure.topLevel(outline);
        boolean usableOutline = outlineTop >= MIN_OUTLINE_ENTRIES;
        if (usableOutline && outline.size() >= RICH_OUTLINE_ENTRIES) {
            return context.complete(jdbc -> {
                TocLocations.save(jdbc, book.bookId(), TocLocation.Source.OUTLINE, List.of(), false, List.of(), null);
                return StageOutcome.done(outline.size() + " entries in the PDF outline");
            });
        }
        var result = TocPageScorer.score(pagesToScan(book, context));
        if (result.ranked().isEmpty()) {
            return context.complete(jdbc -> {
                if (usableOutline) {
                    TocLocations.save(jdbc, book.bookId(), TocLocation.Source.OUTLINE, List.of(), false, List.of(),
                            null);
                    return StageOutcome.done(outline.size() + " entries in the PDF outline");
                }
                TocLocations.save(jdbc, book.bookId(), TocLocation.Source.NONE, List.of(), false, List.of(), null);
                return StageOutcome.done("No contents pages found");
            });
        }
        Candidate best = result.best();
        // Only an ambiguous result is put to the decision; the scorer's best run stays when it accepts no page or
        // when the decision cannot be asked.
        Optional<TocPageDecision.Chosen> chosen = Optional.empty();
        String failure = null;
        if (result.ambiguous()) {
            try {
                chosen = decision.choose(context, book.bookId(), result.ranked());
            } catch (StageCancelledException e) {
                throw e;
            } catch (RuntimeException e) {
                failure = e instanceof ApiException api ? api.code() : e.getClass().getSimpleName();
                log.warn("The contents-page decision for book {} failed: {}", book.id(), e.toString());
            }
        }
        PageRange range = chosen.map(TocPageDecision.Chosen::range).orElse(new PageRange(best.fromPage(), best.toPage()));
        java.util.UUID decisionCall = chosen.map(TocPageDecision.Chosen::callId).orElse(null);
        Optional<TocPageDecision.Chosen> finalChosen = chosen;
        String finalFailure = failure;
        String outlineNote = usableOutline ? "; a coarse PDF outline of " + outline.size() + " entries is kept as a candidate" : "";
        return context.complete(jdbc -> {
            TocLocations.save(jdbc, book.bookId(), TocLocation.Source.SCORED, List.of(range), result.ambiguous(),
                    result.ranked(), decisionCall);
            String summary = String.format(Locale.ROOT, "Contents on PDF pages %s (score %.2f%s)%s%s",
                    range.from() == range.to() ? range.from() : range.from() + "-" + range.to(), best.score(),
                    finalChosen.isPresent() ? ", chosen by a decision among candidates"
                            : finalFailure != null ? ", the scorer's best run: the decision failed (" + finalFailure + ")"
                            : result.ambiguous() ? ", not decisive" : "",
                    outlineNote, "");
            return finalFailure == null ? StageOutcome.done(summary)
                    : StageOutcome.degraded(summary, "the contents-page decision failed (" + finalFailure + ")");
        });
    }

    /** The PDF outline; empty when there is none or it cannot be read. */
    private List<PdfStructure.OutlineEntry> outline(Book book) throws IOException {
        try (PdfLocalCopy copy = cache.openPdf(book.pdfBlobId())) {
            return structure.outline(copy.path());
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
