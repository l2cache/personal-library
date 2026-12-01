package com.personallibrary.processing.internal;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.personallibrary.shared.PdfText;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.io.IOUtils;
import org.apache.pdfbox.io.RandomAccessReadBufferedFile;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.interactive.action.PDActionGoTo;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.destination.PDDestination;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.destination.PDNamedDestination;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageFitWidthDestination;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageXYZDestination;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.outline.PDDocumentOutline;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineNode;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.text.TextPosition;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * What the PDF itself says about its structure, for the fallbacks of {@code SECTION_MAP}: the outline (bookmarks) with
 * the page each entry points to, and headings recognised by font size.
 */
@Component
class PdfStructure {

    private static final Logger log = LoggerFactory.getLogger(PdfStructure.class);

    static final int MAX_ENTRIES = 3000;
    static final int MAX_DEPTH = 6;
    static final int MAX_HEADING_LEVELS = 3;
    static final int MIN_HEADINGS = 3;
    private static final int CANDIDATES_PER_PAGE = 6;

    /**
     * @param level   1 for top level
     * @param pdfPage 1-based, null when the entry does not point to a page
     * @param top     the destination's top edge in points measured down from the top of the page, null when the
     *                destination names none (or the page is rotated)
     */
    record OutlineEntry(String title, int level, Integer pdfPage, Float top) {
    }

    /** A line that is set larger than the body text. */
    record Heading(String title, int level, int pdfPage) {
    }

    /** The outline in document order; empty when there is none or it cannot be read. */
    List<OutlineEntry> outline(Path pdf) throws IOException {
        try (PDDocument document = open(pdf)) {
            PDDocumentOutline outline = document.getDocumentCatalog().getDocumentOutline();
            List<OutlineEntry> entries = new ArrayList<>();
            if (outline != null) {
                collect(document, outline, 1, entries);
            }
            return entries;
        } catch (RuntimeException | StackOverflowError e) {
            log.warn("The outline of {} could not be read: {}", pdf.getFileName(), e.toString());
            return List.of();
        }
    }

    private static void collect(PDDocument document, PDOutlineNode node, int level, List<OutlineEntry> into)
            throws IOException {
        for (PDOutlineItem item : node.children()) {
            if (into.size() >= MAX_ENTRIES) {
                return;
            }
            String title = item.getTitle() == null ? "" : PdfText.sanitise(item.getTitle()).strip();
            Integer page = null;
            Float top = null;
            try {
                var target = item.findDestinationPage(document);
                if (target != null) {
                    int index = document.getPages().indexOf(target);
                    page = index >= 0 ? index + 1 : null;
                    top = page == null ? null : destinationTop(document, item, target);
                }
            } catch (IOException | RuntimeException e) {
                page = null;
                top = null;
            }
            if (!title.isEmpty()) {
                into.add(new OutlineEntry(title, Math.min(level, MAX_DEPTH), page, top));
            }
            if (level < MAX_DEPTH) {
                collect(document, item, level + 1, into);
            }
        }
    }

    /** The top edge of the entry's destination, measured down from the top of the page; null when it names none. */
    private static Float destinationTop(PDDocument document, PDOutlineItem item, PDPage page) throws IOException {
        PDDestination destination = item.getDestination();
        if (destination == null && item.getAction() instanceof PDActionGoTo goTo) {
            destination = goTo.getDestination();
        }
        if (destination instanceof PDNamedDestination named) {
            destination = document.getDocumentCatalog().findNamedDestinationPage(named);
        }
        int top = -1;
        if (destination instanceof PDPageXYZDestination xyz) {
            top = xyz.getTop();
        } else if (destination instanceof PDPageFitWidthDestination fit) {
            top = fit.getTop();
        }
        if (top < 0 || page.getRotation() != 0) {
            return null;
        }
        float fromTop = page.getCropBox().getUpperRightY() - top;
        return fromTop >= 0 && fromTop <= page.getCropBox().getHeight() ? fromTop : null;
    }

    /**
     * For each entry of the outline, the text of the first line of its page at or below the destination's top edge
     * (null where the entry has no destination position or the page has no such line). It lets the section mapper find
     * where on its page a section starts when the title does not read as a line of the text.
     */
    List<String> anchors(Path pdf, List<OutlineEntry> outline) throws IOException {
        List<String> anchors = new ArrayList<>(java.util.Collections.nCopies(outline.size(), null));
        java.util.TreeSet<Integer> wanted = new java.util.TreeSet<>();
        for (OutlineEntry entry : outline) {
            if (entry.pdfPage() != null && entry.top() != null) {
                wanted.add(entry.pdfPage());
            }
        }
        if (wanted.isEmpty()) {
            return anchors;
        }
        try (PDDocument document = open(pdf)) {
            PositionedLines collector = new PositionedLines();
            for (int p : wanted) {
                List<PositionedLines.At> lines;
                try {
                    lines = collector.page(document, p);
                } catch (IOException | RuntimeException e) {
                    continue;
                }
                for (int i = 0; i < outline.size(); i++) {
                    OutlineEntry entry = outline.get(i);
                    if (entry.pdfPage() == null || entry.pdfPage() != p || entry.top() == null) {
                        continue;
                    }
                    float top = entry.top();
                    lines.stream().filter(l -> l.y() >= top).min(Comparator.comparingDouble(PositionedLines.At::y))
                            .ifPresent(l -> anchors.set(index(outline, entry), l.text()));
                }
            }
        } catch (RuntimeException | StackOverflowError e) {
            log.warn("The outline positions of {} could not be read: {}", pdf.getFileName(), e.toString());
        }
        return anchors;
    }

    private static int index(List<OutlineEntry> outline, OutlineEntry entry) {
        for (int i = 0; i < outline.size(); i++) {
            if (outline.get(i) == entry) {
                return i;
            }
        }
        return -1;
    }

    /** The text lines of one page with the distance of their baseline from the top of the page. */
    private static final class PositionedLines extends PDFTextStripper {

        record At(float y, String text) {
        }

        private final List<At> lines = new ArrayList<>();

        PositionedLines() throws IOException {
            setSortByPosition(true);
        }

        List<At> page(PDDocument document, int number) throws IOException {
            lines.clear();
            setStartPage(number);
            setEndPage(number);
            getText(document);
            return List.copyOf(lines);
        }

        @Override
        protected void writeString(String string, List<TextPosition> positions) {
            if (!positions.isEmpty() && !string.isBlank()) {
                lines.add(new At(positions.get(0).getYDirAdj(), PdfText.sanitise(string).strip()));
            }
        }
    }

    /** Number of top-level entries of the outline. */
    static long topLevel(List<OutlineEntry> outline) {
        return outline.stream().filter(e -> e.level() == 1).count();
    }

    // ---------------------------------------------------------------------------------------------------------------

    private record Line(String text, float size, int page, int index) {
    }

    /** Collects the lines of one page with their font size. */
    private static final class LineCollector extends PDFTextStripper {
        final List<Line> lines = new ArrayList<>();
        private final StringBuilder text = new StringBuilder();
        private float size;
        private int page;

        LineCollector() throws IOException {
            setSortByPosition(true);
        }

        void page(int number) {
            page = number;
            lines.clear();
            text.setLength(0);
            size = 0;
        }

        @Override
        protected void writeString(String string, List<TextPosition> positions) {
            if (text.length() > 0) {
                text.append(' ');
            }
            text.append(PdfText.sanitise(string));
            for (TextPosition p : positions) {
                size = Math.max(size, p.getFontSizeInPt());
            }
        }

        @Override
        protected void writeLineSeparator() {
            flush();
        }

        @Override
        protected void writePageEnd() {
            flush();
        }

        private void flush() {
            String line = text.toString().strip();
            if (!line.isEmpty()) {
                lines.add(new Line(line, size, page, lines.size()));
            }
            text.setLength(0);
            size = 0;
        }
    }

    /**
     * Headings recognised by size: lines clearly larger than the body text (the size most characters have), short, not
     * a bare number and not repeated on many pages (running headers). The up to {@value #MAX_HEADING_LEVELS} largest
     * sizes become levels 1 to 3; consecutive heading lines of one size on a page are one heading. Empty when fewer
     * than {@value #MIN_HEADINGS} headings are found or they are on most pages.
     */
    List<Heading> headings(Path pdf, Runnable checkActive) throws IOException {
        Map<Float, Long> chars = new HashMap<>();
        List<Line> candidates = new ArrayList<>();
        int pages;
        try (PDDocument document = open(pdf)) {
            pages = document.getNumberOfPages();
            LineCollector collector = new LineCollector();
            for (int p = 1; p <= pages; p++) {
                checkActive.run();
                collector.page(p);
                collector.setStartPage(p);
                collector.setEndPage(p);
                try {
                    collector.getText(document);
                } catch (IOException | RuntimeException e) {
                    continue;
                }
                List<Line> short_ = new ArrayList<>();
                for (Line line : collector.lines) {
                    chars.merge(round(line.size()), (long) line.text().length(), Long::sum);
                    if (line.text().length() >= 2 && line.text().length() <= 120) {
                        short_.add(line);
                    }
                }
                short_.stream().sorted(Comparator.comparing(Line::size).reversed()).limit(CANDIDATES_PER_PAGE)
                        .forEach(candidates::add);
            }
        } catch (StackOverflowError e) {
            return List.of();
        }
        float body = chars.entrySet().stream().max(Map.Entry.comparingByValue()).map(Map.Entry::getKey).orElse(0f);
        if (body <= 0) {
            return List.of();
        }
        List<Line> large = candidates.stream()
                .filter(l -> l.size() >= body * 1.2f && l.size() >= body + 1.5f)
                .filter(l -> !l.text().matches("[\\p{N}\\p{Punct}\\s]+"))
                .sorted(Comparator.comparingInt(Line::page).thenComparingInt(Line::index)).toList();
        Map<String, Long> repeats = new HashMap<>();
        large.forEach(l -> repeats.merge(SectionMapper.normalise(l.text()), 1L, Long::sum));
        List<Line> kept = large.stream().filter(l -> repeats.get(SectionMapper.normalise(l.text())) <= 3).toList();
        List<Float> sizes = kept.stream().map(l -> round(l.size())).distinct().sorted(Comparator.reverseOrder())
                .limit(MAX_HEADING_LEVELS).toList();
        List<Heading> headings = new ArrayList<>();
        Line previous = null;
        StringBuilder title = new StringBuilder();
        for (Line line : kept) {
            if (!sizes.contains(round(line.size()))) {
                continue;
            }
            boolean continues = previous != null && previous.page() == line.page()
                    && round(previous.size()) == round(line.size()) && previous.index() + 1 == line.index();
            if (continues) {
                title.append(' ').append(line.text());
                Heading last = headings.remove(headings.size() - 1);
                headings.add(new Heading(title.toString(), last.level(), last.pdfPage()));
            } else {
                title.setLength(0);
                title.append(line.text());
                headings.add(new Heading(line.text(), sizes.indexOf(round(line.size())) + 1, line.page()));
            }
            previous = line;
        }
        if (headings.size() < MIN_HEADINGS || headings.size() > pages * 2L
                || headings.stream().map(Heading::pdfPage).distinct().count() > pages * 0.6) {
            return List.of();
        }
        return headings;
    }

    private static float round(float size) {
        return Math.round(size * 2) / 2f;
    }

    private static PDDocument open(Path pdf) throws IOException {
        return Loader.loadPDF(new RandomAccessReadBufferedFile(pdf.toFile()), "", null, null,
                IOUtils.createTempFileOnlyStreamCache());
    }
}
