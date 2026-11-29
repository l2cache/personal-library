package com.personallibrary.processing.internal;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.channels.ClosedChannelException;
import java.nio.file.FileSystemException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.io.IOUtils;
import org.apache.pdfbox.io.RandomAccessReadBufferedFile;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.text.TextPosition;
import org.apache.pdfbox.text.TextPositionComparator;
import org.apache.pdfbox.util.Version;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Extracts the text of a PDF page by page with fixed PDFBox settings, so the same file always yields the same text.
 * Only one page is held at a time; the caller receives each page through a sink and decides what to keep.
 *
 * <p><b>Reading order.</b> {@link PageLayout} splits each page into columns, sidebars, bands and the header and footer
 * margins and orders them; PDFBox then lays out each region. <b>Hyphenation.</b> {@link #dehyphenate} joins words
 * broken at line ends. The stored text is the result of both; see {@code documentation/processing/text-extraction.md}
 * for how it maps back to the page.
 *
 * <p><b>Failures.</b> A page that cannot be parsed is a page-level failure (empty text, counted in the result). An I/O
 * error of the file itself (closed channel, missing file, interruption), an {@link Error} or an interruption of the
 * thread is not a property of the page: it propagates and fails the execution.
 */
@Component
public class PdfTextExtractor {

    /**
     * The version of what the extraction produces: raise it with every change of the settings, the layout, the
     * de-hyphenation or the normalisation. It is the {@code EXTRACT_TEXT} stage's version too, so books extracted
     * with an older output are extracted again (and the stages behind it run again) on the next start.
     */
    static final int OUTPUT_VERSION = 3;

    /**
     * Identifies the extraction algorithm. It changes when PDFBox or the settings or the layout or the normalisation
     * change, which is the signal that stored text may differ from a fresh extraction.
     */
    public static final String EXTRACTOR_VERSION = "pdfbox-" + Version.getVersion() + "/" + OUTPUT_VERSION;

    /** Fraction of the page height, from the top and from the bottom, that counts as header and footer. */
    static final double MARGIN_BAND = 0.08;

    private static final Logger log = LoggerFactory.getLogger(PdfTextExtractor.class);

    /**
     * The extracted page. {@code failed} is true when PDFBox could not parse it (the text is then empty). The tokens are
     * every page-number candidate found in the top and bottom margin.
     */
    public record PageText(int pageNo, String text, List<String> headerTokens, List<String> footerTokens,
            boolean failed) {
    }

    /**
     * One drawn glyph in the page as it is displayed: crop box origin, the page's own {@code /Rotate} applied, origin at
     * the top-left corner, y growing downwards, in points. {@code text} is what the glyph stands for (a ligature
     * stands for several characters). The box runs from the top of the glyph's line height to its baseline.
     */
    public record Glyph(String text, double x, double y, double width, double height) {
    }

    /**
     * The text of a page exactly as {@code EXTRACT_TEXT} stores it, with the glyphs it was made of in reading order.
     * {@code width} and {@code height} are the displayed size of the crop box in points.
     */
    public record PageGeometry(int pageNo, String text, double width, double height, List<Glyph> glyphs) {
    }

    /**
     * Extracts the given pages again, keeping the position of every glyph. The text is made by the very code that makes
     * the stored text, so a character of it can be matched to its glyph; pages that cannot be parsed are left out.
     */
    public List<PageGeometry> geometry(Path pdf, Set<Integer> pageNos) throws IOException {
        try (PDDocument document = Loader.loadPDF(new RandomAccessReadBufferedFile(pdf.toFile()), "", null, null,
                IOUtils.createTempFileOnlyStreamCache())) {
            MarginStripper stripper = new MarginStripper();
            List<PageGeometry> result = new ArrayList<>();
            for (int pageNo : new java.util.TreeSet<>(pageNos)) {
                if (pageNo < 1 || pageNo > document.getNumberOfPages()) {
                    continue;
                }
                PageText text = stripper.page(document, pageNo, true);
                if (text.failed()) {
                    continue;
                }
                PDPage pdPage = document.getPage(pageNo - 1);
                var box = pdPage.getCropBox();
                int rotation = Math.floorMod(pdPage.getRotation(), 360);
                boolean sideways = rotation % 180 != 0;
                double width = sideways ? box.getHeight() : box.getWidth();
                double height = sideways ? box.getWidth() : box.getHeight();
                List<Glyph> glyphs = new ArrayList<>();
                for (TextPosition g : stripper.glyphs) {
                    Glyph glyph = glyph(g, box.getWidth(), box.getHeight(), rotation);
                    if (glyph != null) {
                        glyphs.add(glyph);
                    }
                }
                result.add(new PageGeometry(pageNo, text.text(), width, height, List.copyOf(glyphs)));
            }
            return result;
        }
    }

    /**
     * The glyph in the displayed page. The text matrix is in the crop box's user space (origin at its lower-left
     * corner, y up, page rotation not applied); the glyph is a box of its advance width along the text direction and
     * its height above the baseline, and the page rotation turns user space into the displayed page.
     */
    static Glyph glyph(TextPosition g, double cropWidth, double cropHeight, int rotation) {
        String unicode = g.getUnicode();
        if (unicode == null || unicode.isEmpty()) {
            return null;
        }
        var m = g.getTextMatrix();
        double ux = m.getValue(0, 0);
        double uy = m.getValue(0, 1);
        double length = Math.hypot(ux, uy);
        if (length == 0) {
            return null;
        }
        ux /= length;
        uy /= length;
        double width = g.getWidthDirAdj();
        double height = g.getHeightDir();
        double ox = m.getTranslateX();
        double oy = m.getTranslateY();
        double[][] corners = {{0, 0}, {width, 0}, {0, height}, {width, height}};
        double minX = Double.MAX_VALUE;
        double minY = Double.MAX_VALUE;
        double maxX = -Double.MAX_VALUE;
        double maxY = -Double.MAX_VALUE;
        for (double[] c : corners) {
            double xu = ox + c[0] * ux - c[1] * uy;
            double yu = oy + c[0] * uy + c[1] * ux;
            double x;
            double y;
            switch (rotation) {
                case 90 -> {
                    x = yu;
                    y = xu;
                }
                case 180 -> {
                    x = cropWidth - xu;
                    y = yu;
                }
                case 270 -> {
                    x = cropHeight - yu;
                    y = cropWidth - xu;
                }
                default -> {
                    x = xu;
                    y = cropHeight - yu;
                }
            }
            minX = Math.min(minX, x);
            maxX = Math.max(maxX, x);
            minY = Math.min(minY, y);
            maxY = Math.max(maxY, y);
        }
        return new Glyph(unicode, minX, minY, maxX - minX, maxY - minY);
    }

    /** What the extraction found besides the pages: how many could not be parsed, and the first reasons. */
    public record Summary(int pages, int failedPages, List<String> failureSamples) {
    }

    /** Receives the pages in order. */
    @FunctionalInterface
    public interface PageSink {
        void accept(PageText page) throws IOException;
    }

    /** Called before every page; throws to stop the extraction (cancellation). */
    @FunctionalInterface
    public interface Checkpoint {
        void check();
    }

    /** Opens the PDF and passes every page to the sink. */
    public Summary extract(Path pdf, Checkpoint checkpoint, PageSink sink) throws IOException {
        try (PDDocument document = Loader.loadPDF(new RandomAccessReadBufferedFile(pdf.toFile()), "", null, null,
                IOUtils.createTempFileOnlyStreamCache())) {
            int pages = document.getNumberOfPages();
            MarginStripper stripper = new MarginStripper();
            int failed = 0;
            List<String> samples = new ArrayList<>();
            for (int page = 1; page <= pages; page++) {
                checkpoint.check();
                if (Thread.currentThread().isInterrupted()) {
                    throw new InterruptedIOException("Extraction interrupted at page " + page);
                }
                PageText text = stripper.page(document, page);
                if (text.failed()) {
                    failed++;
                    if (samples.size() < 3) {
                        samples.add("page " + page + ": " + stripper.lastFailure);
                    }
                }
                sink.accept(text);
            }
            if (failed > 0) {
                log.warn("{} of {} pages of {} could not be parsed; first: {}", failed, pages, pdf.getFileName(),
                        samples);
            }
            return new Summary(pages, failed, List.copyOf(samples));
        }
    }

    /**
     * Whether an I/O failure comes from the file or the thread (closed or vanished file, disk error, interruption)
     * rather than from the content of one page.
     */
    static boolean isSystemFailure(Throwable error) {
        for (Throwable t = error; t != null; t = t.getCause() == t ? null : t.getCause()) {
            if (t instanceof ClosedChannelException || t instanceof InterruptedIOException
                    || t instanceof FileSystemException || t instanceof InterruptedException) {
                return true;
            }
            String message = t.getMessage();
            if (t instanceof IOException && message != null && (message.contains("No space left")
                    || message.contains("Input/output error"))) {
                return true;
            }
        }
        return false;
    }

    /** PDFBox stripper with fixed settings: orders regions through {@link PageLayout}, records margin lines. */
    private static final class MarginStripper extends PDFTextStripper {

        private final List<Line> top = new ArrayList<>();
        private final List<Line> bottom = new ArrayList<>();
        String lastFailure;
        final List<TextPosition> glyphs = new ArrayList<>();
        private boolean collecting;

        private record Line(float y, String text) {
        }

        MarginStripper() {
            setSortByPosition(false); // writePage orders the regions itself
            setSuppressDuplicateOverlappingText(true);
            setLineSeparator("\n");
            setWordSeparator(" ");
            setParagraphStart("");
            setParagraphEnd("");
            setPageStart("");
            setPageEnd("");
            setArticleStart("");
            setArticleEnd("\n"); // every layout region ends its last line: no heading glued to the text after it
            setAddMoreFormatting(false);
            setShouldSeparateByBeads(false);
        }

        PageText page(PDDocument document, int pageNo) throws IOException {
            return page(document, pageNo, false);
        }

        /** @param keepGlyphs also keep every glyph of the page, in the order of the text, in {@link #glyphs} */
        PageText page(PDDocument document, int pageNo, boolean keepGlyphs) throws IOException {
            top.clear();
            bottom.clear();
            glyphs.clear();
            collecting = keepGlyphs;
            try {
                setStartPage(pageNo);
                setEndPage(pageNo);
                String text = dehyphenate(normalise(getText(document)));
                return new PageText(pageNo, text, tokens(top, false), tokens(bottom, true), false);
            } catch (IOException e) {
                if (isSystemFailure(e)) {
                    throw e;
                }
                return failed(pageNo, e);
            } catch (RuntimeException e) {
                if (isSystemFailure(e)) {
                    throw new IOException("Extraction failed at page " + pageNo, e);
                }
                return failed(pageNo, e);
            }
        }

        private PageText failed(int pageNo, Exception e) {
            lastFailure = e.toString();
            return new PageText(pageNo, "", List.of(), List.of(), true);
        }

        /** Replaces the page's glyph groups by the layout's regions, in reading order. */
        @Override
        protected void writePage() throws IOException {
            List<List<TextPosition>> articles = getCharactersByArticle();
            List<TextPosition> glyphs = new ArrayList<>();
            articles.forEach(glyphs::addAll);
            if (!glyphs.isEmpty()) {
                List<PageLayout.Box> boxes = new ArrayList<>(glyphs.size());
                boolean[] blank = new boolean[glyphs.size()];
                for (int i = 0; i < glyphs.size(); i++) {
                    TextPosition g = glyphs.get(i);
                    float y = g.getYDirAdj();
                    float x = g.getXDirAdj();
                    boxes.add(new PageLayout.Box(x, x + g.getWidthDirAdj(), y - g.getHeightDir(), y));
                    String unicode = g.getUnicode();
                    blank[i] = unicode == null || unicode.isBlank();
                }
                float pageHeight = glyphs.get(0).getPageHeight();
                List<List<TextPosition>> ordered = new ArrayList<>();
                for (PageLayout.Region region : PageLayout.order(boxes, blank, pageHeight, MARGIN_BAND)) {
                    List<Integer> members = new ArrayList<>(region.members());
                    members.sort(Comparator.naturalOrder()); // the order the PDF drew them
                    List<TextPosition> inRegion = new ArrayList<>(members.size());
                    members.forEach(i -> inRegion.add(glyphs.get(i)));
                    if (!region.streamOrder()) {
                        try {
                            inRegion.sort(new TextPositionComparator());
                        } catch (IllegalArgumentException inconsistentComparator) {
                            // overlapping glyphs can make the geometric order inconsistent; keep the drawing order
                        }
                    }
                    ordered.add(inRegion);
                }
                articles.clear();
                articles.addAll(ordered);
            }
            super.writePage();
        }

        @Override
        protected void writeString(String text, List<TextPosition> positions) throws IOException {
            super.writeString(text, positions);
            if (collecting) {
                glyphs.addAll(positions);
            }
            if (positions.isEmpty()) {
                return;
            }
            TextPosition first = positions.get(0);
            float height = first.getPageHeight();
            float y = first.getYDirAdj();
            if (y <= height * MARGIN_BAND) {
                top.add(new Line(y, text));
            } else if (y >= height * (1 - MARGIN_BAND)) {
                bottom.add(new Line(y, text));
            }
        }

        /** Every page-number candidate of the band's lines, nearest the page edge first, without duplicates. */
        private static List<String> tokens(List<Line> lines, boolean fromBottom) {
            Set<String> result = new LinkedHashSet<>();
            Comparator<Line> byDistanceToEdge = Comparator.comparingDouble(Line::y);
            lines.stream().sorted(fromBottom ? byDistanceToEdge.reversed() : byDistanceToEdge)
                    .forEach(l -> result.addAll(PageNumberTokens.candidates(l.text())));
            return List.copyOf(result);
        }
    }

    /**
     * Makes the text safe to store and stable to compare: line endings are {@code \n}, NUL and other control
     * characters (except tab and newline) are dropped, unpaired surrogates become U+FFFD, trailing whitespace of the
     * page is removed.
     */
    static String normalise(String raw) {
        StringBuilder out = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '\r') {
                if (i + 1 < raw.length() && raw.charAt(i + 1) == '\n') {
                    continue;
                }
                out.append('\n');
            } else if (Character.isHighSurrogate(c)) {
                if (i + 1 < raw.length() && Character.isLowSurrogate(raw.charAt(i + 1))) {
                    out.append(c).append(raw.charAt(++i));
                } else {
                    out.append('�');
                }
            } else if (Character.isLowSurrogate(c)) {
                out.append('�');
            } else if (c == '\n' || c == '\t' || !Character.isISOControl(c)) {
                out.append(c);
            }
        }
        int end = out.length();
        while (end > 0 && Character.isWhitespace(out.charAt(end - 1))) {
            end--;
        }
        return out.substring(0, end);
    }

    private static boolean isHyphen(char c) {
        return c == '-' || c == '‐';
    }

    /**
     * Joins words broken across lines. A line that ends in a hyphen (U+002D or U+2010) after a letter, and whose next
     * line starts with a lower-case letter, loses the hyphen and the line break: {@code inter-\nnational} becomes
     * {@code international}. A hyphen that belongs to a compound ({@code well-\nknown}) is lost too; a following
     * capital, digit or symbol keeps both hyphen and break. Soft hyphens (U+00AD) are removed wherever they occur. The
     * rule works on the finished lines of a page, so a word broken across pages stays broken.
     */
    static String dehyphenate(String text) {
        String clean = text.replace("­", "");
        if (clean.indexOf('-') < 0 && clean.indexOf('‐') < 0) {
            return clean;
        }
        String[] lines = clean.split("\n", -1);
        StringBuilder out = new StringBuilder(clean.length());
        StringBuilder current = new StringBuilder(lines[0]);
        for (int i = 1; i < lines.length; i++) {
            String next = lines[i];
            int end = current.length();
            while (end > 0 && (current.charAt(end - 1) == ' ' || current.charAt(end - 1) == '\t')) {
                end--;
            }
            boolean joins = end >= 2 && isHyphen(current.charAt(end - 1))
                    && Character.isLetter(current.charAt(end - 2)) && !next.isEmpty()
                    && Character.isLowerCase(next.codePointAt(0));
            if (joins) {
                current.setLength(end - 1);
                current.append(next);
            } else {
                out.append(current).append('\n');
                current = new StringBuilder(next);
            }
        }
        return out.append(current).toString();
    }

    /** Recognises a printed page number in a header or footer line. */
    static final class PageNumberTokens {

        private static final Pattern ARABIC = Pattern.compile("\\d{1,4}");
        private static final Pattern ROMAN = Pattern.compile(
                "(?=[MDCLXVI])M{0,3}(CM|CD|D?C{0,3})(XC|XL|L?X{0,3})(IX|IV|V?I{0,3})");
        private static final String EDGE_PUNCTUATION = "-–—·•|()[].,:;*";

        private PageNumberTokens() {
        }

        /**
         * The first and the last word of the line when they are an arabic number (up to 4 digits) or a roman numeral
         * written in one case; empty when there is none. Both are candidates because a footer may carry the number at
         * either end ({@code 12 | Title}, {@code Title | 12}); a spread's {@code 24 25} yields both numbers and the
         * fitter finds that neither forms a one-page-per-number sequence.
         */
        static List<String> candidates(String line) {
            List<String> words = new ArrayList<>();
            for (String word : line.strip().split("\\s+")) {
                String trimmed = trim(word);
                if (!trimmed.isEmpty()) {
                    words.add(trimmed);
                }
            }
            List<String> result = new ArrayList<>(2);
            if (words.isEmpty()) {
                return result;
            }
            String first = words.get(0);
            String last = words.get(words.size() - 1);
            if (isNumber(last)) {
                result.add(last);
            }
            if (isNumber(first) && !first.equals(last) || (isNumber(first) && words.size() > 1 && result.isEmpty())) {
                result.add(first);
            }
            return result;
        }

        static boolean isNumber(String word) {
            if (ARABIC.matcher(word).matches()) {
                return true;
            }
            boolean lower = word.equals(word.toLowerCase(Locale.ROOT));
            boolean upper = word.equals(word.toUpperCase(Locale.ROOT));
            return (lower || upper) && word.length() <= 8 && ROMAN.matcher(word.toUpperCase(Locale.ROOT)).matches();
        }

        private static String trim(String word) {
            int start = 0;
            int end = word.length();
            while (start < end && EDGE_PUNCTUATION.indexOf(word.charAt(start)) >= 0) {
                start++;
            }
            while (end > start && EDGE_PUNCTUATION.indexOf(word.charAt(end - 1)) >= 0) {
                end--;
            }
            return word.substring(start, end);
        }
    }
}
