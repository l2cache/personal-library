package com.personallibrary;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

import org.apache.pdfbox.cos.COSArray;
import org.apache.pdfbox.cos.COSDictionary;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.common.PDPageLabelRange;
import org.apache.pdfbox.pdmodel.common.PDPageLabels;
import org.apache.pdfbox.pdmodel.encryption.AccessPermission;
import org.apache.pdfbox.pdmodel.encryption.StandardProtectionPolicy;

/**
 * Generates PDFs for tests; no binary fixtures are committed. Plain PDFs are written by hand so that a file can be
 * padded to an exact byte size (an unreferenced stream object carries the padding) and written without holding it in
 * memory.
 */
public final class TestPdfFactory {

    private TestPdfFactory() {
    }

    /** A small PDF with {@code pages} empty pages; {@code marker} makes the content (and so the SHA-256) unique. */
    public static byte[] pdf(int pages, String marker) {
        try (ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            write(out, pages, marker, -1);
            return out.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Writes a PDF of exactly {@code exactSize} bytes ({@code -1}: natural size) with {@code pages} pages. */
    public static Path write(Path file, int pages, String marker, long exactSize) throws IOException {
        try (OutputStream out = Files.newOutputStream(file)) {
            write(out, pages, marker, exactSize);
        }
        return file;
    }

    /** A PDF that needs {@code userPassword} to open; the owner password only restricts permissions. */
    public static byte[] encrypted(String userPassword, String ownerPassword, String marker) {
        try (PDDocument document = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            document.addPage(new PDPage());
            document.getDocumentInformation().setTitle(marker);
            StandardProtectionPolicy policy = new StandardProtectionPolicy(ownerPassword, userPassword,
                    new AccessPermission());
            policy.setEncryptionKeyLength(128);
            document.protect(policy);
            document.save(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    /** One range of a /PageLabels tree: from page index {@code startIndex} on, in {@code style} (null: prefix only). */
    public record LabelRange(int startIndex, String style, String prefix, int start) {
        public static final String DECIMAL = PDPageLabelRange.STYLE_DECIMAL;
        public static final String ROMAN_LOWER = PDPageLabelRange.STYLE_ROMAN_LOWER;
        public static final String ROMAN_UPPER = PDPageLabelRange.STYLE_ROMAN_UPPER;
        public static final String LETTERS_LOWER = PDPageLabelRange.STYLE_LETTERS_LOWER;
        public static final String LETTERS_UPPER = PDPageLabelRange.STYLE_LETTERS_UPPER;

        public static LabelRange of(int startIndex, String style) {
            return new LabelRange(startIndex, style, null, 1);
        }
    }

    /** A PDF with {@code pages} pages and a /PageLabels tree made of the given ranges. */
    public static byte[] withPageLabels(int pages, String marker, LabelRange... ranges) {
        try (PDDocument document = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            for (int i = 0; i < pages; i++) {
                document.addPage(new PDPage());
            }
            document.getDocumentInformation().setTitle(marker);
            PDPageLabels labels = new PDPageLabels(document);
            for (LabelRange range : ranges) {
                PDPageLabelRange item = new PDPageLabelRange();
                item.setStyle(range.style());
                if (range.prefix() != null) {
                    item.setPrefix(range.prefix());
                }
                item.setStart(range.start());
                labels.setLabelItem(range.startIndex(), item);
            }
            document.getDocumentCatalog().setPageLabels(labels);
            document.save(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * A PDF with {@code romanPages} front pages labelled i, ii, iii, ... followed by {@code arabicPages} pages
     * labelled 1, 2, 3, ... (the /PageLabels tree has two ranges).
     */
    public static byte[] withRomanThenArabicLabels(int romanPages, int arabicPages, String marker) {
        return withPageLabels(romanPages + arabicPages, marker, LabelRange.of(0, LabelRange.ROMAN_LOWER),
                LabelRange.of(romanPages, LabelRange.DECIMAL));
    }

    /** A PDF whose /PageLabels tree is a node that lists itself as its own kid. */
    public static byte[] withCyclicPageLabels(String marker) {
        COSDictionary node = new COSDictionary();
        COSArray kids = new COSArray();
        kids.add(node);
        node.setItem(COSName.KIDS, kids);
        return withRawPageLabels(marker, node);
    }

    /** A PDF whose /PageLabels number tree holds entries of the wrong types. */
    public static byte[] withGarbagePageLabels(String marker) {
        COSDictionary node = new COSDictionary();
        COSArray nums = new COSArray();
        nums.add(COSName.getPDFName("NotANumber"));
        nums.add(COSName.getPDFName("NotADictionary"));
        node.setItem(COSName.NUMS, nums);
        return withRawPageLabels(marker, node);
    }

    /**
     * A PDF with one page per text (drawn in Helvetica, so it has a text layer), the given document properties
     * (null: not set) and a marker that makes the content unique.
     */
    public static byte[] withText(String marker, String title, String author, String... pageTexts) {
        try (PDDocument document = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            org.apache.pdfbox.pdmodel.font.PDType1Font font = new org.apache.pdfbox.pdmodel.font.PDType1Font(
                    org.apache.pdfbox.pdmodel.font.Standard14Fonts.FontName.HELVETICA);
            for (String text : pageTexts) {
                PDPage page = new PDPage();
                document.addPage(page);
                try (org.apache.pdfbox.pdmodel.PDPageContentStream content =
                        new org.apache.pdfbox.pdmodel.PDPageContentStream(document, page)) {
                    content.beginText();
                    content.setFont(font, 18);
                    content.newLineAtOffset(72, 700);
                    content.showText(text);
                    content.endText();
                }
            }
            document.getDocumentInformation().setSubject(marker);
            if (title != null) {
                document.getDocumentInformation().setTitle(title);
            }
            if (author != null) {
                document.getDocumentInformation().setAuthor(author);
            }
            document.save(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    /** A PDF whose single page is rotated by {@code rotation} degrees (landscape media box 600 x 200 before rotating). */
    public static byte[] rotated(String marker, int rotation) {
        try (PDDocument document = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            PDPage page = new PDPage(new org.apache.pdfbox.pdmodel.common.PDRectangle(600, 200));
            page.setRotation(rotation);
            document.addPage(page);
            document.getDocumentInformation().setSubject(marker);
            document.save(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    /** A one-page PDF whose page is {@code width} x {@code height} points (a sliver for the extremes). */
    public static byte[] withPageSize(String marker, float width, float height) {
        try (PDDocument document = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            document.addPage(new PDPage(new org.apache.pdfbox.pdmodel.common.PDRectangle(width, height)));
            document.getDocumentInformation().setSubject(marker);
            document.save(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * A scan: one page that is a single raster image of a title page ({@code lines} drawn large), with no text
     * layer and no document properties besides the marker.
     */
    public static byte[] scanned(String marker, String... lines) {
        try (PDDocument document = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            java.awt.image.BufferedImage image = new java.awt.image.BufferedImage(850, 1100,
                    java.awt.image.BufferedImage.TYPE_INT_RGB);
            java.awt.Graphics2D g = image.createGraphics();
            try {
                g.setColor(java.awt.Color.WHITE);
                g.fillRect(0, 0, image.getWidth(), image.getHeight());
                g.setColor(java.awt.Color.BLACK);
                g.setRenderingHint(java.awt.RenderingHints.KEY_TEXT_ANTIALIASING,
                        java.awt.RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
                g.setFont(new java.awt.Font(java.awt.Font.SERIF, java.awt.Font.BOLD, 56));
                int y = 300;
                for (String line : lines) {
                    g.drawString(line, 60, y);
                    y += 110;
                }
            } finally {
                g.dispose();
            }
            PDPage page = new PDPage(new org.apache.pdfbox.pdmodel.common.PDRectangle(425, 550));
            document.addPage(page);
            org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject xobject =
                    org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory.createFromImage(document, image);
            try (org.apache.pdfbox.pdmodel.PDPageContentStream content =
                    new org.apache.pdfbox.pdmodel.PDPageContentStream(document, page)) {
                content.drawImage(xobject, 0, 0, 425, 550);
            }
            document.getDocumentInformation().setSubject(marker);
            document.save(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static byte[] withRawPageLabels(String marker, COSDictionary labels) {
        try (PDDocument document = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            document.addPage(new PDPage());
            document.addPage(new PDPage());
            document.getDocumentInformation().setTitle(marker);
            document.getDocumentCatalog().getCOSObject().setItem(COSName.getPDFName("PageLabels"), labels);
            document.save(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void write(OutputStream out, int pages, String marker, long exactSize) throws IOException {
        if (exactSize < 0) {
            Layout layout = new Layout(pages, marker, 0, false);
            out.write(layout.head);
            out.write(layout.tail);
            return;
        }
        long padding = Math.max(0, exactSize - new Layout(pages, marker, 0, true).total());
        Layout layout = new Layout(pages, marker, padding, true);
        for (int i = 0; i < 10 && layout.total() != exactSize; i++) {
            padding += exactSize - layout.total();
            layout = new Layout(pages, marker, padding, true);
        }
        if (layout.total() != exactSize) {
            throw new IllegalStateException("Cannot reach exact size " + exactSize);
        }
        out.write(layout.head);
        byte[] chunk = new byte[64 * 1024];
        Arrays.fill(chunk, (byte) 'x');
        for (long left = padding; left > 0; left -= chunk.length) {
            out.write(chunk, 0, (int) Math.min(chunk.length, left));
        }
        out.write(layout.tail);
    }

    /** Bytes before the padding ({@code head}) and after it ({@code tail}) of one PDF. */
    private static final class Layout {
        final byte[] head;
        final byte[] tail;
        final long padding;

        Layout(int pages, String marker, long padding, boolean padded) {
            this.padding = padding;
            ByteArrayOutputStream headOut = new ByteArrayOutputStream();
            int objects = 2 + pages + 1 + (padded ? 1 : 0); // catalog, pages node, pages, info, padding
            long[] offsets = new long[objects + 1];
            put(headOut, "%PDF-1.4\n");
            offsets[1] = headOut.size();
            put(headOut, "1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n");
            offsets[2] = headOut.size();
            StringBuilder kids = new StringBuilder();
            for (int i = 0; i < pages; i++) {
                kids.append(3 + i).append(" 0 R ");
            }
            put(headOut, "2 0 obj\n<< /Type /Pages /Count " + pages + " /Kids [" + kids + "] >>\nendobj\n");
            for (int i = 0; i < pages; i++) {
                offsets[3 + i] = headOut.size();
                put(headOut, (3 + i) + " 0 obj\n<< /Type /Page /Parent 2 0 R /MediaBox [0 0 200 200] >>\nendobj\n");
            }
            int info = 3 + pages;
            offsets[info] = headOut.size();
            put(headOut, info + " 0 obj\n<< /Title (" + marker.replaceAll("[()\\\\]", "") + ") >>\nendobj\n");
            if (padded) {
                offsets[info + 1] = headOut.size();
                put(headOut, (info + 1) + " 0 obj\n<< /Length " + padding + " >>\nstream\n");
            }
            head = headOut.toByteArray();

            String endStream = padded ? "\nendstream\nendobj\n" : "";
            long xrefOffset = head.length + padding + endStream.length();
            StringBuilder xref = new StringBuilder(endStream);
            xref.append("xref\n0 ").append(objects + 1).append('\n');
            xref.append("0000000000 65535 f \n");
            for (int i = 1; i <= objects; i++) {
                xref.append(String.format("%010d 00000 n \n", offsets[i]));
            }
            xref.append("trailer\n<< /Size ").append(objects + 1).append(" /Root 1 0 R /Info ").append(info)
                    .append(" 0 R >>\nstartxref\n").append(xrefOffset).append("\n%%EOF\n");
            tail = xref.toString().getBytes(StandardCharsets.US_ASCII);
        }

        long total() {
            return head.length + padding + tail.length;
        }

        private static void put(ByteArrayOutputStream out, String text) {
            out.writeBytes(text.getBytes(StandardCharsets.US_ASCII));
        }
    }
}
