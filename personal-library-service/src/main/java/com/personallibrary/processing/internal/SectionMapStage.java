package com.personallibrary.processing.internal;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;

import com.personallibrary.catalog.Book;
import com.personallibrary.catalog.BookService;
import com.personallibrary.catalog.PageRange;
import com.personallibrary.processing.SectionTree.Kind;
import com.personallibrary.processing.SectionTree.KindBasis;
import com.personallibrary.processing.SectionTree.PageBasis;
import com.personallibrary.processing.SectionTree.Source;
import com.personallibrary.processing.Stage;
import com.personallibrary.processing.StageContext;
import com.personallibrary.processing.StageKey;
import com.personallibrary.processing.StageOutcome;
import com.personallibrary.processing.TocLocation;
import com.personallibrary.shared.BookId;
import com.personallibrary.storage.CacheDirectory;
import com.personallibrary.storage.PdfLocalCopy;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Builds the section tree of the book. The first strategy that yields a tree wins:
 * <ol>
 * <li>the entries parsed from the contents pages, when at least {@value #MIN_ENTRIES} were parsed and at least half of
 * them could be placed in the book;</li>
 * <li>the PDF outline, when it has at least {@value #MIN_ENTRIES} top-level entries;</li>
 * <li>headings recognised by font size;</li>
 * <li>fixed blocks of {@value #SYNTHETIC_PAGES} pages, so that every book has boundaries.</li>
 * </ol>
 * The kind of every section of the first three comes from the decision {@code processing/section-kind}, or from
 * {@link SectionKindHeuristic} where the decision gave no accepted answer. The tree replaces the previous one in the
 * final transaction.
 */
@Component
class SectionMapStage implements Stage {

    static final int MIN_ENTRIES = 3;
    static final int SYNTHETIC_PAGES = 20;
    static final double MIN_RESOLVED_SHARE = 0.5;

    private final BookService books;
    private final CacheDirectory cache;
    private final TocLocations locations;
    private final TocParseStage tocParse;
    private final PdfStructure structure;
    private final SectionKinds kinds;
    private final JdbcTemplate jdbc;

    SectionMapStage(BookService books, CacheDirectory cache, TocLocations locations, TocParseStage tocParse,
            PdfStructure structure, SectionKinds kinds, JdbcTemplate jdbc) {
        this.books = books;
        this.cache = cache;
        this.locations = locations;
        this.tocParse = tocParse;
        this.structure = structure;
        this.kinds = kinds;
        this.jdbc = jdbc;
    }

    @Override
    public StageKey key() {
        return StageKey.SECTION_MAP;
    }

    @Override
    public Set<StageKey> after() {
        return Set.of(StageKey.PAGE_LABELS, StageKey.TOC_LOCATE, StageKey.TOC_PARSE);
    }

    /** The pages of the active text and what the mapper needs of them. */
    private record Pages(List<SectionMapper.PageFacts> facts, boolean labelsUsable, boolean textLayer) {
    }

    @Override
    public StageOutcome runOnline(StageContext context) throws IOException {
        Book book = books.get(context.bookId()).book();
        BookId bookId = book.bookId();
        context.checkActive();
        Pages pages = loadPages(bookId);
        if (pages.facts().size() != book.pageCount()) {
            throw new IllegalStateException("The text of book " + bookId + " has " + pages.facts().size()
                    + " pages, the book " + book.pageCount());
        }
        TocLocation location = locations.find(bookId).orElseThrow(
                () -> new IllegalStateException("The contents of book " + bookId + " were not located"));
        SectionMapper.PageText text = page -> pageText(bookId, page);
        Set<Integer> tocPages = new HashSet<>();
        OptionalInt tocFirst = OptionalInt.empty();
        for (PageRange range : location.ranges()) {
            for (int p = range.from(); p <= range.to(); p++) {
                tocPages.add(p);
            }
            tocFirst = OptionalInt.of(tocFirst.isPresent() ? Math.min(tocFirst.getAsInt(), range.from()) : range.from());
        }

        Source source = null;
        SectionMapper.Result mapped = null;
        String note = "";
        List<SectionMapper.Entry> tocEntries = List.of();
        if (location.source() == TocLocation.Source.USER || location.source() == TocLocation.Source.SCORED) {
            tocEntries = tocParse.storedEntries(bookId).stream()
                    .map(e -> new SectionMapper.Entry(e.title(), e.level(), e.page(), null)).toList();
            if (tocEntries.size() >= MIN_ENTRIES) {
                context.checkActive();
                SectionMapper.Result result = SectionMapper.map(tocEntries, pages.facts(), pages.labelsUsable(), text,
                        tocPages, tocFirst);
                if (result.resolvedCount() >= Math.ceil(tocEntries.size() * MIN_RESOLVED_SHARE)) {
                    source = Source.TOC;
                    mapped = result;
                } else {
                    note = String.format(Locale.ROOT, "; the contents could not be placed (%d of %d entries)",
                            result.resolvedCount(), tocEntries.size());
                }
            }
        }
        if (source == null) {
            try (PdfLocalCopy copy = cache.openPdf(book.pdfBlobId())) {
                var outline = structure.outline(copy.path());
                if (PdfStructure.topLevel(outline) >= MIN_ENTRIES) {
                    source = Source.OUTLINE;
                    mapped = SectionMapper.map(outline.stream()
                            .map(o -> new SectionMapper.Entry(o.title(), o.level(), null, o.pdfPage())).toList(),
                            pages.facts(), pages.labelsUsable(), text, Set.of(), OptionalInt.empty());
                }
                if (source == null && pages.textLayer()) {
                    context.checkActive();
                    var headings = structure.headings(copy.path(), context::checkActive);
                    if (headings.size() >= PdfStructure.MIN_HEADINGS) {
                        source = Source.HEADINGS;
                        mapped = SectionMapper.map(headings.stream()
                                .map(h -> new SectionMapper.Entry(h.title(), h.level(), null, h.pdfPage())).toList(),
                                pages.facts(), pages.labelsUsable(), text, Set.of(), OptionalInt.empty());
                    }
                }
            }
        }

        List<Sections.Row> rows;
        String summary;
        if (source == null) {
            rows = synthetic(pages.facts());
            source = Source.SYNTHETIC;
            summary = rows.size() + " blocks of " + SYNTHETIC_PAGES + " pages (no contents, outline or headings)" + note;
        } else {
            rows = withKinds(context, book, mapped, pages.facts());
            long unresolved = mapped.nodes().size() - mapped.resolvedCount();
            summary = String.format(Locale.ROOT, "%d sections from the %s%s%s%s", mapped.nodes().size(),
                    switch (source) {
                        case TOC -> "contents";
                        case OUTLINE -> "PDF outline";
                        default -> "headings";
                    },
                    mapped.offset() != null ? String.format(Locale.ROOT, ", page offset %+d", mapped.offset()) : "",
                    unresolved > 0 ? String.format(Locale.ROOT, ", %d without a page", unresolved) : "", note);
        }
        Source finalSource = source;
        List<Sections.Row> finalRows = rows;
        String finalSummary = summary;
        context.checkActive();
        return context.complete(t -> {
            Sections.replace(t, bookId, finalSource, finalRows);
            return StageOutcome.done(finalSummary);
        });
    }

    private List<Sections.Row> withKinds(StageContext context, Book book, SectionMapper.Result mapped,
            List<SectionMapper.PageFacts> pages) {
        List<SectionKinds.EntryInfo> infos = mapped.nodes().stream()
                .map(n -> new SectionKinds.EntryInfo(n.entry().title(), n.depth(), n.entry().printedLabel())).toList();
        String title = book.identification() == null ? null : book.identification().title();
        SectionKinds.Decided decided = kinds.decide(context, book.bookId(), title, infos);
        List<Sections.Row> rows = new ArrayList<>();
        for (SectionMapper.Node node : mapped.nodes()) {
            Kind decidedKind = decided.kinds().get(node.index());
            Kind kind = decidedKind != null ? decidedKind : SectionKindHeuristic.kind(node.entry().title(), node.depth());
            KindBasis basis = decidedKind != null ? KindBasis.DECISION : KindBasis.HEURISTIC;
            String label = node.entry().printedLabel();
            if (label == null && node.pdfStart() != null) {
                label = pages.get(node.pdfStart() - 1).label();
            }
            rows.add(new Sections.Row(node.parent(), node.depth(), kind, basis, node.entry().title(), label,
                    node.pdfStart(), node.pdfEnd(), node.charStart(), node.charEnd(), node.basis()));
        }
        return rows;
    }

    private static List<Sections.Row> synthetic(List<SectionMapper.PageFacts> pages) {
        List<Sections.Row> rows = new ArrayList<>();
        for (int from = 1; from <= pages.size(); from += SYNTHETIC_PAGES) {
            int to = Math.min(pages.size(), from + SYNTHETIC_PAGES - 1);
            rows.add(new Sections.Row(-1, 1, Kind.SECTION, KindBasis.DEFAULT,
                    from == to ? "Page " + from : "Pages " + from + "–" + to, pages.get(from - 1).label(), from, to,
                    pages.get(from - 1).charStart(), pages.get(to - 1).charEnd(), PageBasis.SYNTHETIC));
        }
        return rows;
    }

    private Pages loadPages(BookId bookId) {
        List<SectionMapper.PageFacts> facts = new ArrayList<>();
        jdbc.query("""
                SELECT page_no, char_start, char_end, printed_label, left(text, 1500) FROM book_page_active
                WHERE book_id = ? ORDER BY page_no""", rs -> {
                    facts.add(new SectionMapper.PageFacts(rs.getInt(1), rs.getLong(2), rs.getLong(3), rs.getString(4),
                            SectionMapper.topOf(rs.getString(5))));
                }, bookId.value());
        Optional<Boolean> textLayer = jdbc.query("SELECT has_text_layer FROM book_text WHERE book_id = ?",
                rs -> rs.next() ? Optional.of(rs.getBoolean(1)) : Optional.empty(), bookId.value());
        long labelled = facts.stream().filter(f -> f.label() != null).count();
        boolean usable = labelled > 0 && labelled * 10 >= facts.size() * 3L;
        return new Pages(facts, usable, textLayer.orElse(false));
    }

    private String pageText(BookId bookId, int page) {
        return jdbc.query("SELECT text FROM book_page_active WHERE book_id = ? AND page_no = ?",
                rs -> rs.next() ? rs.getString(1) : "", bookId.value(), page);
    }
}
