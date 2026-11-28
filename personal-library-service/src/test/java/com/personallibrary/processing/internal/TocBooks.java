package com.personallibrary.processing.internal;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDPageLabelRange;
import org.apache.pdfbox.pdmodel.common.PDPageLabels;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageFitDestination;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageXYZDestination;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.outline.PDDocumentOutline;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineNode;

/**
 * Books with chapters, contents pages, a PDF outline and page labels, generated for the section tests: every page is a
 * list of lines with a font size, so headings can be larger than the body text.
 */
final class TocBooks {

    private TocBooks() {
    }

    /** A line of text; {@code gapBefore} is extra space above it (a paragraph or a heading gap). */
    record Line(String text, int size, int gapBefore) {
        Line(String text, int size) {
            this(text, size, 0);
        }

        static Line spaced(String text, int size, int gapBefore) {
            return new Line(text, size, gapBefore);
        }

        static Line body(String text) {
            return new Line(text, 11);
        }

        static Line heading(String text, int size) {
            return new Line(text, size);
        }
    }

    /**
     * An outline entry that points to a 1-based page; entries nest by {@code level}. {@code line}: the destination
     * also names the top edge of the line with this text on that page (null: the whole page).
     */
    record Bookmark(String title, int level, int page, String line) {
        Bookmark(String title, int level, int page) {
            this(title, level, page, null);
        }

        /** An entry whose destination is the line that reads as its title. */
        static Bookmark positioned(String title, int level, int page) {
            return new Bookmark(title, level, page, title);
        }
    }

    /** A page label range: from the 0-based page index on, in the style (null: none), numbering from {@code start}. */
    record Labels(int fromIndex, String style, int start) {
    }

    static List<Line> prose(int page) {
        List<Line> lines = new ArrayList<>();
        for (String line : TestBooks.prose(page)) {
            lines.add(Line.body(line));
        }
        return lines;
    }

    /** A page that starts with a heading line (or lines) and continues with prose. */
    static List<Line> chapter(int page, int size, String... headingLines) {
        List<Line> lines = new ArrayList<>();
        for (String heading : headingLines) {
            lines.add(Line.heading(heading, size));
        }
        lines.addAll(prose(page));
        return lines;
    }

    /** A contents page: a heading (optional) and one line per entry, title then dot leaders then the printed page. */
    static List<Line> contents(boolean heading, String... entries) {
        List<Line> lines = new ArrayList<>();
        if (heading) {
            lines.add(Line.body("Contents"));
        }
        for (String entry : entries) {
            lines.add(Line.body(entry));
        }
        return lines;
    }

    static byte[] build(String marker, List<List<Line>> pages, List<Bookmark> outline, List<Labels> labels) {
        try (PDDocument document = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            PDType1Font font = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
            Map<String, Float> tops = new HashMap<>();
            int pageNumber = 0;
            for (List<Line> lines : pages) {
                PDPage page = new PDPage();
                document.addPage(page);
                pageNumber++;
                try (PDPageContentStream content = new PDPageContentStream(document, page)) {
                    float y = 700;
                    for (Line line : lines) {
                        y -= line.gapBefore();
                        tops.putIfAbsent(pageNumber + "|" + line.text(), y + line.size());
                        content.beginText();
                        content.setFont(font, line.size());
                        content.newLineAtOffset(72, y);
                        content.showText(line.text());
                        content.endText();
                        y -= line.size() + 9;
                    }
                }
            }
            if (!outline.isEmpty()) {
                PDDocumentOutline root = new PDDocumentOutline();
                document.getDocumentCatalog().setDocumentOutline(root);
                PDOutlineNode[] parents = new PDOutlineNode[8];
                parents[0] = root;
                for (Bookmark bookmark : outline) {
                    PDOutlineItem item = new PDOutlineItem();
                    item.setTitle(bookmark.title());
                    Float top = bookmark.line() != null ? tops.get(bookmark.page() + "|" + bookmark.line()) : null;
                    if (top != null) {
                        PDPageXYZDestination destination = new PDPageXYZDestination();
                        destination.setPage(document.getPage(bookmark.page() - 1));
                        destination.setLeft(0);
                        destination.setTop(Math.round(top));
                        item.setDestination(destination);
                    } else {
                        PDPageFitDestination destination = new PDPageFitDestination();
                        destination.setPage(document.getPage(bookmark.page() - 1));
                        item.setDestination(destination);
                    }
                    parents[bookmark.level() - 1].addLast(item);
                    parents[bookmark.level()] = item;
                }
            }
            if (!labels.isEmpty()) {
                PDPageLabels pageLabels = new PDPageLabels(document);
                for (Labels range : labels) {
                    PDPageLabelRange item = new PDPageLabelRange();
                    item.setStyle(range.style());
                    item.setStart(range.start());
                    pageLabels.setLabelItem(range.fromIndex(), item);
                }
                document.getDocumentCatalog().setPageLabels(pageLabels);
            }
            document.getDocumentInformation().setSubject(marker);
            document.save(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    /** A dot-leader contents line: {@code "Chapter 1 Memory ........ 7"}. */
    static String entry(String title, String page) {
        return title + " ........ " + page;
    }

    /**
     * A 30-page book whose contents are on the last two pages (29-30). PDF pages 1-2 are unnumbered front pages, PDF
     * page 3 is printed page 1 (decimal labels from index 2). Chapters start at printed pages 1, 8, 15 and 21, the
     * bibliography at 25; each chapter has two sections. Every title is the heading line of its page.
     */
    static byte[] contentsAtBack(String marker, boolean withLabels) {
        return contentsAtBack(marker, withLabels, List.of());
    }

    /** The same book with a PDF outline (a coarse one, for the tests of the choice between outline and contents). */
    static byte[] contentsAtBack(String marker, boolean withLabels, List<Bookmark> outline) {
        return build(marker, contentsAtBackPages(BACK_ENTRIES), outline,
                withLabels ? List.of(new Labels(2, PDPageLabelRange.STYLE_DECIMAL, 1)) : List.of());
    }

    static final String[][] TWIN_ENTRIES = {
            {"Chapter 1 Memory", "1", "2", "40"}, {"1.1 Short term", "2", "3", "3"},
            {"Chapter 2 Attention", "1", "5", "90"}, {"2.1 Selective", "2", "6", "5"},
            {"Chapter 3 Language", "1", "8", "77"}, {"3.1 Syntax", "2", "9", "9"},
            {"Chapter 4 Reasoning", "1", "11", "2"}, {"4.1 Logic", "2", "12", "12"},
            {"Chapter 5 Emotion", "1", "13", "60"}};

    /**
     * A 20-page book with two pages that look like a contents: PDF page 2 has the heading and a list whose titles and
     * page numbers do not fit the book (so it scores best and cannot be placed), PDF page 5 lists the chapters with
     * the right numbers and has no heading. Printed page 1 is PDF page 6 (decimal labels from index 5); chapter headings are on the pages the
     * right numbers name.
     */
    static byte[] twinContents(String marker) {
        List<List<Line>> pages = new ArrayList<>();
        for (int p = 1; p <= 20; p++) {
            pages.add(prose(p));
        }
        List<String> scrambled = new ArrayList<>();
        List<String> right = new ArrayList<>();
        int number = 0;
        for (String[] entry : TWIN_ENTRIES) {
            // a look-alike list: entries that are not in the book, with numbers that fit nothing
            scrambled.add(entry("Table " + (++number) + " Results of the study", entry[3]));
            right.add(entry(entry[0], entry[2]));
            int pdfPage = Integer.parseInt(entry[2]) + 5;
            pages.set(pdfPage - 1, chapter(pdfPage, entry[1].equals("1") ? 18 : 14, entry[0]));
        }
        pages.set(1, contents(true, scrambled.toArray(String[]::new)));
        pages.set(4, contents(false, right.toArray(String[]::new)));
        return build(marker, pages, List.of(), List.of(new Labels(0, null, 1),
                new Labels(5, PDPageLabelRange.STYLE_DECIMAL, 1)));
    }

    /**
     * A book whose contents list {@code entries} entries, {@code perPage} to a page, on PDF pages 2 to
     * {@code 1 + ceil(entries / perPage)}; the body has 100 pages and the entries name them in order.
     */
    static byte[] longContents(String marker, int entries, int perPage) {
        List<List<Line>> pages = new ArrayList<>();
        pages.add(prose(1));
        for (int from = 0; from < entries; from += perPage) {
            List<String> lines = new ArrayList<>();
            for (int i = from; i < Math.min(entries, from + perPage); i++) {
                lines.add(entry(String.format("Topic %04d Alpha", i + 1), Integer.toString(1 + i / 10)));
            }
            pages.add(contents(from == 0, lines.toArray(String[]::new)));
        }
        for (int p = 1; p <= 100; p++) {
            pages.add(prose(p));
        }
        return build(marker, pages, List.of(), List.of());
    }

    static final String[][] BACK_ENTRIES = {
            {"Chapter 1 Memory", "1", "1"}, {"1.1 Short term memory", "1", "4"},
            {"1.2 Long term memory", "1", "6"}, {"Chapter 2 Attention", "1", "8"},
            {"2.1 Selective attention", "2", "11"}, {"2.2 Divided attention", "2", "13"},
            {"Chapter 3 Language", "1", "15"}, {"3.1 Syntax", "2", "17"}, {"3.2 Meaning", "2", "19"},
            {"Chapter 4 Reasoning", "1", "21"}, {"Bibliography", "1", "25"}, {"Index", "1", "26"}};

    private static List<List<Line>> contentsAtBackPages(String[][] entries) {
        List<List<Line>> pages = new ArrayList<>();
        for (int p = 1; p <= 28; p++) {
            pages.add(prose(p));
        }
        for (String[] entry : entries) {
            int pdfPage = Integer.parseInt(entry[2]) + 2;
            pages.set(pdfPage - 1, chapter(pdfPage, entry[1].equals("1") ? 18 : 14, entry[0]));
        }
        List<String> lines = new ArrayList<>();
        for (String[] entry : entries) {
            lines.add(entry(entry[0], entry[2]));
        }
        pages.add(contents(true, lines.subList(0, 6).toArray(String[]::new)));
        pages.add(contents(false, lines.subList(6, lines.size()).toArray(String[]::new)));
        return pages;
    }
}
