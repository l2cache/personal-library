package com.personallibrary.processing.internal;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import com.personallibrary.catalog.Book;
import com.personallibrary.catalog.BookService;
import com.personallibrary.catalog.PageLabelSource;
import com.personallibrary.catalog.PageRange;
import com.personallibrary.processing.SectionTree;
import com.personallibrary.processing.SectionTree.Kind;
import com.personallibrary.processing.SectionTree.KindBasis;
import com.personallibrary.processing.SectionTree.PageBasis;
import com.personallibrary.processing.SectionTree.Source;
import com.personallibrary.processing.Stage;
import com.personallibrary.processing.StageCancelledException;
import com.personallibrary.processing.StageContext;
import com.personallibrary.processing.StageKey;
import com.personallibrary.processing.StageOutcome;
import com.personallibrary.processing.TocLocation;
import com.personallibrary.processing.TocLocation.Candidate;
import com.personallibrary.processing.internal.SectionSelection.Attempt;
import com.personallibrary.shared.ApiException;
import com.personallibrary.shared.BookId;
import com.personallibrary.storage.CacheDirectory;
import com.personallibrary.storage.PdfLocalCopy;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Builds the section tree of the book. Every strategy that has something to offer builds a tree and
 * {@link SectionSelection} picks the best by placement quality and richness:
 * <ol>
 * <li>the entries parsed from the contents pages ({@code TOC_PARSE}); when that contents cannot be placed, the next
 * ranked candidate contents pages of {@code TOC_LOCATE} are read and tried, a few at most;</li>
 * <li>the PDF outline;</li>
 * <li>headings recognised by font size, only when neither of the above is usable;</li>
 * <li>fixed blocks of pages, so that every book has boundaries.</li>
 * </ol>
 * The stage never depends on {@code TOC_PARSE} succeeding: without parsed entries it falls back down the list, and a
 * failed contents parse stays visible as the failure of its own stage. The kind of every listed entry comes from the
 * decision {@code processing/section-kind}, or from {@link SectionKindHeuristic} where the decision gave no accepted
 * answer or could not be asked (the summary says so). The tree, tied to the generation of the text it was computed
 * from, replaces the previous one in the final transaction; so do the printed page labels derived from the contents
 * when the book has none.
 *
 * <p>The limits (entries, placed share, block size) are the constants of this class and of
 * {@link SectionSelection}.
 */
@Component
class SectionMapStage implements Stage {

    static final int MIN_ENTRIES = SectionSelection.MIN_ENTRIES;
    static final int SYNTHETIC_PAGES = 20;
    /** Further ranked contents candidates tried when the chosen one cannot be placed. */
    static final int MAX_ALTERNATES = 2;
    /** Page labels derived from the table of contents are used only when at least this share of pages has none. */
    static final double LABELS_USABLE_SHARE = 0.3;

    private final BookService books;
    private final CacheDirectory cache;
    private final TocLocations locations;
    private final TocParseStage tocParse;
    private final TocParser parser;
    private final PdfStructure structure;
    private final SectionKinds kinds;
    private final JdbcTemplate jdbc;

    SectionMapStage(BookService books, CacheDirectory cache, TocLocations locations, TocParseStage tocParse,
            TocParser parser, PdfStructure structure, SectionKinds kinds, JdbcTemplate jdbc) {
        this.books = books;
        this.cache = cache;
        this.locations = locations;
        this.tocParse = tocParse;
        this.parser = parser;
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
        return Set.of(StageKey.PAGE_LABELS, StageKey.TOC_LOCATE);
    }

    @Override
    public Set<StageKey> softAfter() {
        return Set.of(StageKey.TOC_PARSE);
    }

    @Override
    public int version() {
        return 4;
    }

    /** The pages of the active text and what the mapper needs of them. */
    private record Pages(List<SectionMapper.PageFacts> facts, boolean labelsUsable, boolean textLayer, long generation,
            String extractorVersion, String labelSource) {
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
        List<SectionMapper.Run> runs = new ArrayList<>();
        for (PageRange range : location.ranges()) {
            runs.add(new SectionMapper.Run(range.from(), range.to()));
        }

        // No section starts on the pages of any contents candidate, whichever of them is read.
        Set<Integer> otherPages = new java.util.HashSet<>();
        for (Candidate candidate : location.candidates()) {
            for (int p = candidate.fromPage(); p <= candidate.toPage(); p++) {
                otherPages.add(p);
            }
        }

        List<Attempt> attempts = new ArrayList<>();
        List<String> notes = new ArrayList<>();
        // What a failing vendor cost the result: the stage ends with this fallback, marked degraded, and is retried.
        List<String> degraded = new ArrayList<>();

        // 1. The contents pages: the chosen run, then further ranked candidates when it cannot be placed.
        if (location.source() == TocLocation.Source.USER || location.source() == TocLocation.Source.SCORED) {
            var stored = tocParse.stored(bookId, location.ranges());
            if (stored.isEmpty() || stored.get().entries().isEmpty()) {
                notes.add("no parsed contents on PDF pages " + PageRange.format(location.ranges()));
            } else {
                context.checkActive();
                attempts.add(attempt(Source.TOC, "contents on PDF pages " + PageRange.format(location.ranges()),
                        toEntries(stored.get().entries()), pages, text, runs, PageBasis.OUTLINE, otherPages));
            }
            if (attempts.isEmpty() || !attempts.get(0).eligible()) {
                for (Candidate candidate : alternates(location)) {
                    context.checkActive();
                    Attempt alternate = alternate(context, bookId, candidate, pages, text, notes, degraded,
                            otherPages);
                    if (alternate != null) {
                        attempts.add(alternate);
                        if (alternate.eligible()) {
                            break;
                        }
                    }
                }
            }
        }

        // 2. The PDF outline, and 3. headings when nothing else is usable.
        try (PdfLocalCopy copy = cache.openPdf(book.pdfBlobId())) {
            var outline = structure.outline(copy.path());
            if (PdfStructure.topLevel(outline) >= MIN_ENTRIES) {
                List<String> anchors = structure.anchors(copy.path(), outline);
                List<SectionMapper.Entry> entries = new ArrayList<>();
                for (int i = 0; i < outline.size(); i++) {
                    var o = outline.get(i);
                    entries.add(new SectionMapper.Entry(o.title(), o.level(), null, o.pdfPage(), anchors.get(i)));
                }
                attempts.add(attempt(Source.OUTLINE, "PDF outline", entries, pages, text, runs, PageBasis.OUTLINE,
                        otherPages));
            }
            if (SectionSelection.choose(attempts).isEmpty() && pages.textLayer()) {
                context.checkActive();
                var headings = structure.headings(copy.path(), context::checkActive);
                if (headings.size() >= PdfStructure.MIN_HEADINGS) {
                    attempts.add(attempt(Source.HEADINGS, "headings", headings.stream()
                            .map(h -> new SectionMapper.Entry(h.title(), h.level(), null, h.pdfPage())).toList(),
                            pages, text, runs, PageBasis.SCAN, otherPages));
                }
            }
        }

        var winner = SectionSelection.choose(attempts);
        List<Sections.Row> rows;
        Source source;
        List<String> summary = new ArrayList<>();
        SectionMapper.Result mapped = null;
        if (winner.isEmpty()) {
            rows = synthetic(pages.facts());
            source = Source.SYNTHETIC;
            summary.add(rows.size() + " blocks of " + SYNTHETIC_PAGES + " pages (no usable contents, outline or "
                    + "headings)");
        } else {
            mapped = winner.get().result();
            source = winner.get().source();
            SectionKinds.Decided decided = decideKinds(context, book, mapped);
            rows = rows(mapped, decided, pages.facts());
            long unresolved = mapped.entryCount() - mapped.resolvedCount();
            summary.add(String.format(Locale.ROOT, "%d sections from the %s%s%s", rows.size(),
                    switch (source) {
                        case TOC -> "contents";
                        case OUTLINE -> "PDF outline";
                        default -> "headings";
                    },
                    mapped.offset() != null ? String.format(Locale.ROOT, ", page offset %+d", mapped.offset()) : "",
                    unresolved > 0 ? String.format(Locale.ROOT, ", %d without a page", unresolved) : ""));
            if (decided.failure() != null) {
                summary.add("kinds by the keyword rule: the kind decision failed (" + decided.failure() + ")");
                degraded.add("the kind decision failed (" + decided.failure() + ")");
            }
            notes.addAll(mapped.notes());
        }
        if (!attempts.isEmpty()) {
            String tried = String.join("; ", attempts.stream().map(Attempt::describe).toList());
            summary.add("tried " + tried + (winner.isPresent()
                    ? "; chose the " + winner.get().label() + " (" + SectionSelection.reason(attempts, winner.get())
                    + ")" : ""));
        }
        summary.addAll(notes);

        List<String> offsetLabels = mapped == null ? null : offsetLabels(mapped, pages, location);
        if (offsetLabels != null) {
            summary.add("printed page labels derived from the contents offset");
        }
        Source finalSource = source;
        List<Sections.Row> finalRows = rows;
        String finalSummary = String.join("; ", summary);
        context.checkActive();
        return context.complete(t -> {
            Long generation = t.query("SELECT generation FROM book_text WHERE book_id = ? FOR SHARE",
                    rs -> rs.next() ? rs.getLong(1) : null, bookId.value());
            if (generation == null || generation != pages.generation()) {
                throw new IllegalStateException("The text of book " + bookId + " changed while its sections were "
                        + "being mapped");
            }
            Sections.replace(t, bookId, finalSource, pages.generation(), pages.extractorVersion(), finalRows);
            writeOffsetLabels(t, bookId, pages.generation(), offsetLabels);
            return degraded.isEmpty() ? StageOutcome.done(finalSummary)
                    : StageOutcome.degraded(finalSummary, String.join("; ", degraded));
        });
    }

    private Attempt attempt(Source source, String label, List<SectionMapper.Entry> entries, Pages pages,
            SectionMapper.PageText text, List<SectionMapper.Run> runs, PageBasis direct,
            Set<Integer> otherPages) {
        SectionMapper.Result result = SectionMapper.map(entries, pages.facts(), pages.labelsUsable(), text, runs,
                direct, otherPages);
        return new Attempt(source, label, (int) result.entryCount(), (int) result.resolvedCount(), result);
    }

    private static List<SectionMapper.Entry> toEntries(List<TocParseStage.Entry> parsed) {
        return parsed.stream().map(e -> new SectionMapper.Entry(e.title(), e.level(), e.page(), null)).toList();
    }

    /** The next ranked candidates that do not overlap the chosen pages, at most {@value #MAX_ALTERNATES}. */
    private static List<Candidate> alternates(TocLocation location) {
        List<Candidate> result = new ArrayList<>();
        for (Candidate candidate : location.candidates()) {
            boolean overlaps = location.ranges().stream()
                    .anyMatch(r -> candidate.fromPage() <= r.to() && candidate.toPage() >= r.from());
            if (!overlaps && result.size() < MAX_ALTERNATES) {
                result.add(candidate);
            }
        }
        return result;
    }

    private Attempt alternate(StageContext context, BookId bookId, Candidate candidate, Pages pages,
            SectionMapper.PageText text, List<String> notes, List<String> degraded, Set<Integer> otherPages) {
        PageRange range = new PageRange(candidate.fromPage(), candidate.toPage());
        String label = "contents on PDF pages " + PageRange.format(List.of(range));
        try {
            TocParser.Parsed parsed = parser.parse(context, bookId, List.of(range));
            if (parsed.entries().isEmpty()) {
                notes.add("no entries on the candidate " + label);
                return null;
            }
            return attempt(Source.TOC, label, toEntries(parsed.entries()), pages, text,
                    List.of(new SectionMapper.Run(range.from(), range.to())), PageBasis.OUTLINE, otherPages);
        } catch (StageCancelledException e) {
            throw e;
        } catch (RuntimeException e) {
            String code = e instanceof ApiException api ? api.code() : e.getClass().getSimpleName();
            notes.add("the candidate " + label + " could not be read (" + code + ")");
            degraded.add("the candidate " + label + " could not be read (" + code + ")");
            return null;
        }
    }

    /** The kinds of the listed entries (the sections the mapper created have theirs already). */
    private SectionKinds.Decided decideKinds(StageContext context, Book book, SectionMapper.Result mapped) {
        List<SectionKinds.EntryInfo> infos = new ArrayList<>();
        for (SectionMapper.Node node : mapped.nodes()) {
            if (node.kind() == null) {
                infos.add(new SectionKinds.EntryInfo(node.entry().title(), node.depth(), node.entry().printedLabel()));
            }
        }
        String title = book.identification() == null ? null : book.identification().title();
        return kinds.decide(context, book.bookId(), title, infos);
    }

    private List<Sections.Row> rows(SectionMapper.Result mapped, SectionKinds.Decided decided,
            List<SectionMapper.PageFacts> pages) {
        List<Sections.Row> rows = new ArrayList<>();
        int entry = 0;
        for (SectionMapper.Node node : mapped.nodes()) {
            Kind kind;
            KindBasis basis;
            if (node.kind() != null) {
                kind = node.kind();
                basis = KindBasis.DEFAULT;
            } else {
                Kind decidedKind = decided.kinds().get(entry++);
                kind = decidedKind != null ? decidedKind
                        : SectionKindHeuristic.kind(node.entry().title(), node.depth());
                basis = decidedKind != null ? KindBasis.DECISION : KindBasis.HEURISTIC;
            }
            String label = node.entry().printedLabel();
            if (label == null && node.pdfStart() != null) {
                label = pages.get(node.pdfStart() - 1).label();
            }
            rows.add(new Sections.Row(node.parent(), node.depth(), kind, basis, node.entry().title(), label,
                    node.pdfStart(), node.pdfEnd(), node.charStart(), node.charEnd(), node.basis(), node.startBasis()));
        }
        return rows;
    }

    /** Fixed blocks of pages that tile the whole text: a block ends where the next one starts. */
    private static List<Sections.Row> synthetic(List<SectionMapper.PageFacts> pages) {
        List<Sections.Row> rows = new ArrayList<>();
        for (int from = 1; from <= pages.size(); from += SYNTHETIC_PAGES) {
            int to = Math.min(pages.size(), from + SYNTHETIC_PAGES - 1);
            long end = to < pages.size() ? pages.get(to).charStart() : pages.get(to - 1).charEnd();
            rows.add(new Sections.Row(-1, 1, Kind.SECTION, KindBasis.DEFAULT,
                    from == to ? "Page " + from : "Pages " + from + "–" + to, pages.get(from - 1).label(), from, to,
                    pages.get(from - 1).charStart(), end, PageBasis.SYNTHETIC, SectionTree.StartBasis.PAGE_START));
        }
        return rows;
    }

    /**
     * The printed labels the contents' fitted offset implies, one per page of the book (null where none): the pages
     * from the first to the last section placed by the offset, minus the contents pages. Only when the book has no
     * labels of its own; a better source is never replaced.
     */
    private List<String> offsetLabels(SectionMapper.Result mapped, Pages pages, TocLocation location) {
        boolean none = pages.facts().stream().noneMatch(f -> f.label() != null);
        boolean replaceable = PageLabelSource.NONE.name().equals(pages.labelSource())
                || PageLabelSource.TOC_OFFSET.name().equals(pages.labelSource()) || pages.labelSource() == null;
        if (mapped.offset() == null || !none || !replaceable) {
            return null;
        }
        int first = Integer.MAX_VALUE;
        int last = 0;
        for (SectionMapper.Node node : mapped.nodes()) {
            if (node.basis() == PageBasis.OFFSET) {
                first = Math.min(first, node.pdfStart());
                last = Math.max(last, node.pdfEnd());
            }
        }
        if (last == 0) {
            return null;
        }
        List<String> labels = new ArrayList<>();
        for (int p = 1; p <= pages.facts().size(); p++) {
            final int page = p;
            boolean inContents = location.ranges().stream().anyMatch(r -> page >= r.from() && page <= r.to());
            int number = p - mapped.offset();
            labels.add(p >= first && p <= last && number >= 1 && !inContents ? Integer.toString(number) : null);
        }
        return labels;
    }

    /**
     * Replaces the labels this stage derived earlier with the ones now derived ({@code labels} null: none). Labels
     * from any other source are never touched.
     */
    private static void writeOffsetLabels(JdbcTemplate t, BookId bookId, long generation, List<String> labels) {
        t.update("""
                UPDATE book_page SET printed_label = NULL, label_source = 'NONE'
                WHERE book_id = ? AND generation = ? AND label_source = 'TOC_OFFSET'""", bookId.value(), generation);
        t.update("UPDATE book_text SET label_source = 'NONE' WHERE book_id = ? AND label_source = 'TOC_OFFSET'",
                bookId.value());
        if (labels == null) {
            return;
        }
        List<Object[]> batch = new ArrayList<>();
        for (int i = 0; i < labels.size(); i++) {
            if (labels.get(i) != null) {
                batch.add(new Object[] {labels.get(i), bookId.value(), generation, i + 1});
            }
        }
        if (!batch.isEmpty()) {
            t.batchUpdate("""
                    UPDATE book_page SET printed_label = ?, label_source = 'TOC_OFFSET'
                    WHERE book_id = ? AND generation = ? AND page_no = ?""", batch);
            t.update("UPDATE book_text SET label_source = 'TOC_OFFSET' WHERE book_id = ?", bookId.value());
        }
    }

    private Pages loadPages(BookId bookId) {
        var head = jdbc.query("""
                SELECT generation, extractor_version, has_text_layer, label_source FROM book_text WHERE book_id = ?""",
                (rs, n) -> new Object[] {rs.getLong(1), rs.getString(2), rs.getBoolean(3), rs.getString(4)},
                bookId.value());
        if (head.isEmpty()) {
            throw new IllegalStateException("The text of book " + bookId + " was not extracted");
        }
        String labelSource = (String) head.get(0)[3];
        // Labels this stage derived itself are not evidence for its own placement: map as if there were none.
        boolean ignoreLabels = PageLabelSource.TOC_OFFSET.name().equals(labelSource);
        List<SectionMapper.PageFacts> facts = new ArrayList<>();
        jdbc.query("""
                SELECT page_no, char_start, char_end, printed_label, left(text, 1500) FROM book_page_active
                WHERE book_id = ? ORDER BY page_no""", rs -> {
                    facts.add(new SectionMapper.PageFacts(rs.getInt(1), rs.getLong(2), rs.getLong(3),
                            ignoreLabels ? null : rs.getString(4), SectionMapper.topOf(rs.getString(5))));
                }, bookId.value());
        long labelled = facts.stream().filter(f -> f.label() != null).count();
        boolean usable = labelled > 0 && labelled >= facts.size() * LABELS_USABLE_SHARE;
        return new Pages(facts, usable, (Boolean) head.get(0)[2], (Long) head.get(0)[0], (String) head.get(0)[1],
                labelSource);
    }

    private String pageText(BookId bookId, int page) {
        return jdbc.query("SELECT text FROM book_page_active WHERE book_id = ? AND page_no = ?",
                rs -> rs.next() ? rs.getString(1) : "", bookId.value(), page);
    }
}
