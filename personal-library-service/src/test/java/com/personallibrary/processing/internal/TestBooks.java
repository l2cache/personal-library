package com.personallibrary.processing.internal;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;

/** PDFs with a text layer, page numbers in the footer and contents pages, generated for the pipeline tests. */
final class TestBooks {

    private TestBooks() {
    }

    /** One page: body lines, an optional running header and an optional page number in the footer. */
    record PageSpec(List<String> body, String header, String footer) {
        static PageSpec of(String footer, String... body) {
            return new PageSpec(List.of(body), null, footer);
        }
    }

    /** A text run at a position (PDF user space: origin bottom left, y up). */
    record Placed(float x, float y, int size, String text) {
    }

    /** A PDF whose pages hold the given runs, drawn in the given order. */
    static byte[] placedPdf(String marker, List<List<Placed>> pages) {
        try (PDDocument document = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            PDType1Font font = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
            for (List<Placed> runs : pages) {
                PDPage page = new PDPage();
                document.addPage(page);
                try (PDPageContentStream content = new PDPageContentStream(document, page)) {
                    for (Placed run : runs) {
                        text(content, font, run.size(), run.x(), run.y(), run.text());
                    }
                }
            }
            document.getDocumentInformation().setSubject(marker);
            document.save(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Lines of ordinary prose, none of which ends in a number. */
    static String[] prose(int page) {
        return new String[] {"The quick brown fox number " + "x".repeat(1 + page % 3) + " jumps over the lazy dog",
                "Aggregates keep their invariants inside one transaction boundary",
                "A repository hands out whole aggregates and nothing else",
                "Events carry facts about what already happened in the domain",
                "Services coordinate work that does not belong to one entity",
                "Marker " + page + " ends here, with words"};
    }

    static byte[] pdf(String marker, List<PageSpec> pages) {
        try (PDDocument document = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            PDType1Font font = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
            for (PageSpec spec : pages) {
                PDPage page = new PDPage();
                document.addPage(page);
                try (PDPageContentStream content = new PDPageContentStream(document, page)) {
                    float y = 700;
                    for (String line : spec.body()) {
                        text(content, font, 11, 72, y, line);
                        y -= 20;
                    }
                    if (spec.header() != null) {
                        text(content, font, 9, 72, 770, spec.header());
                    }
                    if (spec.footer() != null) {
                        text(content, font, 9, 300, 30, spec.footer());
                    }
                }
            }
            document.getDocumentInformation().setSubject(marker);
            document.save(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void text(PDPageContentStream content, PDType1Font font, int size, float x, float y, String line)
            throws IOException {
        content.beginText();
        content.setFont(font, size);
        content.newLineAtOffset(x, y);
        content.showText(line);
        content.endText();
    }

    /**
     * A book of {@code pages} prose pages whose footer carries the page number {@code pdfPage - offset} from PDF page
     * {@code offset + 1} on (the first {@code offset} pages are unnumbered front pages).
     */
    static byte[] numbered(String marker, int pages, int offset) {
        List<PageSpec> specs = new ArrayList<>();
        for (int p = 1; p <= pages; p++) {
            specs.add(PageSpec.of(p > offset ? Integer.toString(p - offset) : null, prose(p)));
        }
        return pdf(marker, specs);
    }

    /** The lines of a contents page: a heading (optional) and {@code entries} entries with dot leaders. */
    static String[] contents(boolean heading, int firstEntry, int entries) {
        List<String> lines = new ArrayList<>();
        if (heading) {
            lines.add("Contents");
        }
        for (int i = 0; i < entries; i++) {
            lines.add("Chapter " + (firstEntry + i) + " Some chapter title ........ " + (10 + 12 * (firstEntry + i)));
        }
        return lines.toArray(String[]::new);
    }

    /** A book whose last two pages hold the contents. */
    static byte[] contentsAtBack(String marker, int pages) {
        List<PageSpec> specs = new ArrayList<>();
        for (int p = 1; p <= pages - 2; p++) {
            specs.add(PageSpec.of(null, prose(p)));
        }
        specs.add(PageSpec.of(null, contents(true, 1, 14)));
        specs.add(PageSpec.of(null, contents(false, 15, 14)));
        return pdf(marker, specs);
    }
}
