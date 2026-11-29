package com.personallibrary.conversation.internal;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

import com.personallibrary.conversation.Citation;
import com.personallibrary.conversation.CitationAnchor;
import com.personallibrary.conversation.CitationHighlight;
import com.personallibrary.conversation.CitationHighlight.Status;
import com.personallibrary.processing.BookIndex;
import com.personallibrary.processing.HighlightService;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Computes the rectangles of a citation's supporting span.
 *
 * <ul>
 *   <li>When the book still has the text generation the citation was made from, the stored character range is used, after
 *       it was <em>checked</em>: the text at the range (page furniture left out) must be the cited text of the anchor.
 *       Citations made before page furniture was accounted for can hold a range that is shifted by the length of a running
 *       header; such a range is not trusted, the span is found again through the anchor and the corrected range and pages
 *       are stored with the citation.</li>
 *   <li>Otherwise the span is looked for in the current text through the anchor ({@link AnchorRelocator}); a tie between
 *       equally good places is broken by the pages the citation was made on, and when it cannot be broken the span is not
 *       located: never guessed.</li>
 *   <li>A span that cannot be found, or whose pages cannot be matched to the glyphs of the PDF, is stored as
 *       {@code NOT_LOCATED} with the reason; a PDF that cannot be read is stored as such and tried again after an hour.</li>
 * </ul>
 *
 * Nothing here throws: whatever goes wrong leaves the citation without a highlight for now.
 */
@Component
public class CitationHighlighter {

    private static final Logger log = LoggerFactory.getLogger(CitationHighlighter.class);
    /** A stored "the PDF could not be read" is tried again after this long. */
    static final Duration UNREADABLE_RETRY = Duration.ofHours(1);

    /** A citation with its anchor. */
    public record Item(Citation citation, CitationAnchor anchor) {
    }

    /** The span of a citation corrected after the stored range did not hold the cited text. */
    public record SpanFix(long charStart, long charEnd, int pdfPage, int pdfPageEnd, String printedPage,
            String printedPageEnd) {
    }

    /** @param fix null unless the stored range was corrected */
    public record Result(CitationHighlight highlight, SpanFix fix) {
    }

    private final HighlightService highlights;
    private final BookIndex index;

    CitationHighlighter(HighlightService highlights, BookIndex index) {
        this.highlights = highlights;
        this.index = index;
    }

    /** Computes one citation; empty when that cannot be done now (the citation stays as it is). */
    public Optional<Result> compute(Citation citation, CitationAnchor anchor) {
        return Optional.ofNullable(compute(List.of(new Item(citation, anchor))).get(citation.id()));
    }

    /**
     * Computes several citations, opening the PDF of each book once. A citation that cannot be computed now has no entry.
     */
    public Map<UUID, Result> compute(List<Item> items) {
        record Plan(Item item, Status status, long generation, long start, long end, SpanFix fix) {
        }
        Map<UUID, Result> results = new LinkedHashMap<>();
        Map<String, List<Plan>> byBook = new LinkedHashMap<>();
        for (Item item : items) {
            Citation citation = item.citation();
            try {
                Optional<Long> active = highlights.activeGeneration(citation.bookId());
                if (active.isEmpty()) {
                    results.put(citation.id(), new Result(CitationHighlight.notLocated(null, "NO_TEXT"), null));
                    continue;
                }
                long generation = active.get();
                Plan plan = null;
                boolean own = citation.textGeneration() != null && citation.charStart() != null
                        && citation.charEnd() != null && citation.textGeneration() == generation;
                if (own && holdsTheCitedText(citation, item.anchor(), generation)) {
                    plan = new Plan(item, Status.LOCATED, generation, citation.charStart(), citation.charEnd(), null);
                } else if (item.anchor() != null) {
                    Optional<HighlightService.ActiveText> text = highlights.activeText(citation.bookId());
                    Optional<AnchorRelocator.Found> found = text.isEmpty() ? Optional.empty()
                            : relocate(citation, item.anchor(), text.get());
                    if (found.isPresent()) {
                        SpanFix fix = own ? fixOf(citation, generation, found.get()) : null;
                        plan = new Plan(item, Status.RELOCATED, text.get().generation(), found.get().start(),
                                found.get().end(), fix);
                    }
                }
                if (plan == null) {
                    results.put(citation.id(), new Result(CitationHighlight.notLocated(generation, "NOT_FOUND"), null));
                } else {
                    byBook.computeIfAbsent(citation.bookId() + "@" + plan.generation(), k -> new ArrayList<>()).add(plan);
                }
            } catch (RuntimeException e) {
                log.warn("The highlight of citation {} could not be computed now: {}", citation.id(), e.toString());
            }
        }
        for (List<Plan> plans : byBook.values()) {
            Citation first = plans.get(0).item().citation();
            long generation = plans.get(0).generation();
            try {
                List<HighlightService.Located> located = highlights.rectangles(first.bookId(), generation,
                        plans.stream().map(p -> new HighlightService.Range(p.start(), p.end())).toList());
                for (int i = 0; i < plans.size(); i++) {
                    Plan plan = plans.get(i);
                    HighlightService.Located l = located.get(i);
                    CitationHighlight highlight = switch (l.outcome()) {
                        case LOCATED -> new CitationHighlight(plan.status(), plan.generation(), plan.start(), plan.end(),
                                l.pages(), generation, l.partial(), null, HighlightService.ALGORITHM_VERSION,
                                Instant.now());
                        case NOT_ALIGNED -> CitationHighlight.notLocated(generation, "NOT_ALIGNED");
                        case PDF_UNREADABLE -> CitationHighlight.notLocated(generation, "PDF_UNREADABLE");
                        case TEXT_CHANGED -> null; // the text changed while we worked: try again on the next read
                    };
                    if (highlight != null) {
                        results.put(plan.item().citation().id(), new Result(highlight, plan.fix()));
                    }
                }
            } catch (RuntimeException e) {
                log.warn("The highlights of book {} could not be computed now: {}", first.bookId(), e.toString());
            }
        }
        return results;
    }

    /**
     * Finds the span in the current text. The anchor holds the text the model saw, without running headers and footers, so
     * it is looked for in the text without them and the answer is mapped back to the book's own offsets (a header may
     * stand inside the span).
     */
    private Optional<AnchorRelocator.Found> relocate(Citation citation, CitationAnchor anchor,
            HighlightService.ActiveText active) {
        int[] cps = active.text().codePoints().toArray();
        boolean[] removed = new boolean[cps.length];
        for (long[] line : active.furniture()) {
            for (long p = Math.max(0, line[0]); p < line[1] && p < cps.length; p++) {
                removed[(int) p] = true;
            }
        }
        StringBuilder stripped = new StringBuilder(active.text().length());
        int[] absolute = new int[cps.length];
        int kept = 0;
        for (int i = 0; i < cps.length; i++) {
            if (!removed[i]) {
                stripped.appendCodePoint(cps[i]);
                absolute[kept++] = i;
            }
        }
        long generation = active.generation();
        return AnchorRelocator.find(stripped.toString(), anchor, f -> onCitedPages(citation, generation,
                new AnchorRelocator.Found(absolute[(int) f.start()], absolute[(int) f.end() - 1] + 1L, f.method())))
                .map(f -> new AnchorRelocator.Found(absolute[(int) f.start()], absolute[(int) f.end() - 1] + 1L,
                        f.method()));
    }

    /** Whether the text at the stored range, without page furniture, is the cited text (letters and digits compared). */
    private boolean holdsTheCitedText(Citation citation, CitationAnchor anchor, long generation) {
        if (anchor == null || anchor.text() == null) {
            return true; // nothing to check against
        }
        Optional<HighlightService.BookSlice> slice = highlights.slice(citation.bookId(), generation,
                citation.charStart(), citation.charEnd());
        if (slice.isEmpty()) {
            return false;
        }
        return lettersOf(withoutFurniture(slice.get(), citation.charStart())).equals(lettersOf(anchor.text()));
    }

    /** The text of a slice without the lines that are page furniture. */
    public static String withoutFurniture(HighlightService.BookSlice slice, long start) {
        int[] cps = slice.text().codePoints().toArray();
        boolean[] removed = new boolean[cps.length];
        for (long[] line : slice.furniture()) {
            for (long p = Math.max(line[0], start); p < line[1] && p - start < cps.length; p++) {
                removed[(int) (p - start)] = true;
            }
        }
        StringBuilder out = new StringBuilder(slice.text().length());
        for (int i = 0; i < cps.length; i++) {
            if (!removed[i]) {
                out.appendCodePoint(cps[i]);
            }
        }
        return out.toString();
    }

    static String lettersOf(String text) {
        StringBuilder out = new StringBuilder(text.length());
        text.codePoints().filter(Character::isLetterOrDigit).forEach(out::appendCodePoint);
        return out.toString();
    }

    private boolean onCitedPages(Citation citation, long generation, AnchorRelocator.Found found) {
        Optional<BookIndex.PageSpan> pages = index.pageSpan(citation.bookId(), generation, found.start(), found.end());
        return pages.isPresent() && pages.get().startPage() <= citation.pdfPageEnd()
                && pages.get().endPage() >= citation.pdfPage();
    }

    private SpanFix fixOf(Citation citation, long generation, AnchorRelocator.Found found) {
        Optional<BookIndex.PageSpan> pages = index.pageSpan(citation.bookId(), generation, found.start(), found.end());
        return pages.map(p -> new SpanFix(found.start(), found.end(), p.startPage(), p.endPage(), p.startLabel(),
                p.endLabel())).orElseGet(() -> new SpanFix(found.start(), found.end(), citation.pdfPage(),
                        citation.pdfPageEnd(), citation.printedPage(), citation.printedPageEnd()));
    }

    /**
     * Whether a stored highlight is out of date: none yet, made by another algorithm version, a span that was not located
     * looked for in an older text, or a PDF that could not be read an hour ago.
     */
    public boolean stale(Citation citation) {
        CitationHighlight highlight = citation.highlight();
        if (highlight == null || highlight.algorithm() != HighlightService.ALGORITHM_VERSION) {
            return true;
        }
        if (highlight.status() != Status.NOT_LOCATED) {
            return false;
        }
        if ("PDF_UNREADABLE".equals(highlight.reason())) {
            return highlight.computedAt() == null
                    || highlight.computedAt().isBefore(Instant.now().minus(UNREADABLE_RETRY));
        }
        try {
            return !Objects.equals(highlights.activeGeneration(citation.bookId()).orElse(null),
                    highlight.checkedGeneration());
        } catch (RuntimeException e) {
            return false;
        }
    }
}
