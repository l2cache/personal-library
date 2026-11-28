package com.personallibrary.processing.internal;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.io.IOUtils;
import org.apache.pdfbox.io.RandomAccessReadBufferedFile;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.text.TextPosition;
import org.apache.pdfbox.util.Version;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Extracts the text of a PDF page by page with fixed PDFBox settings, so the same file always yields the same text.
 * Only one page is held at a time; the caller receives each page through a sink and decides what to keep.
 *
 * <p>Besides the text, each page yields the page-number candidates found in its top and bottom margin
 * (see {@link PageNumberTokens}).
 */
@Component
public class PdfTextExtractor {

    /**
     * Identifies the extraction algorithm. It changes when PDFBox or the settings or the normalisation change, which
     * is the signal that stored text may differ from a fresh extraction.
     */
    public static final String EXTRACTOR_VERSION = "pdfbox-" + Version.getVersion() + "/1";

    /** Fraction of the page height, from the top and from the bottom, that counts as header and footer. */
    static final double MARGIN_BAND = 0.08;

    private static final Logger log = LoggerFactory.getLogger(PdfTextExtractor.class);

    /** The extracted page. {@code failed} is true when PDFBox could not read it (the text is then empty). */
    public record PageText(int pageNo, String text, String headerToken, String footerToken, boolean failed) {
    }

    /** Receives the pages in order. */
    @FunctionalInterface
    public interface PageSink {
        void accept(PageText page) throws IOException;
    }

    /** Opens the PDF and passes every page to the sink. Returns the number of pages. */
    public int extract(Path pdf, PageSink sink) throws IOException {
        try (PDDocument document = Loader.loadPDF(new RandomAccessReadBufferedFile(pdf.toFile()), "", null, null,
                IOUtils.createTempFileOnlyStreamCache())) {
            int pages = document.getNumberOfPages();
            MarginStripper stripper = new MarginStripper();
            for (int page = 1; page <= pages; page++) {
                sink.accept(stripper.page(document, page));
            }
            return pages;
        }
    }

    /** PDFBox stripper with fixed settings that also records the lines in the top and bottom margin. */
    private static final class MarginStripper extends PDFTextStripper {

        private final List<Line> top = new ArrayList<>();
        private final List<Line> bottom = new ArrayList<>();

        private record Line(float y, String text) {
        }

        MarginStripper() {
            setSortByPosition(true);
            setSuppressDuplicateOverlappingText(true);
            setLineSeparator("\n");
            setWordSeparator(" ");
            setParagraphStart("");
            setParagraphEnd("");
            setPageStart("");
            setPageEnd("");
            setArticleStart("");
            setArticleEnd("");
            setAddMoreFormatting(false);
            setShouldSeparateByBeads(false);
        }

        PageText page(PDDocument document, int pageNo) {
            top.clear();
            bottom.clear();
            try {
                setStartPage(pageNo);
                setEndPage(pageNo);
                String text = normalise(getText(document));
                return new PageText(pageNo, text, token(top), token(bottom), false);
            } catch (IOException | RuntimeException e) {
                log.warn("Page {} could not be extracted: {}", pageNo, e.toString());
                return new PageText(pageNo, "", null, null, true);
            }
        }

        @Override
        protected void writeString(String text, List<TextPosition> positions) throws IOException {
            super.writeString(text, positions);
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

        /** The page-number candidate of the line nearest the page edge that has one. */
        private static String token(List<Line> lines) {
            return lines.stream().sorted(java.util.Comparator.comparingDouble(Line::y)).map(l -> PageNumberTokens
                    .candidate(l.text())).filter(java.util.Objects::nonNull).findFirst().orElse(null);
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

    /** Recognises a printed page number in a header or footer line. */
    static final class PageNumberTokens {

        private static final Pattern ARABIC = Pattern.compile("\\d{1,4}");
        private static final Pattern ROMAN = Pattern.compile(
                "(?=[MDCLXVI])M{0,3}(CM|CD|D?C{0,3})(XC|XL|L?X{0,3})(IX|IV|V?I{0,3})");
        private static final String EDGE_PUNCTUATION = "-–—·•|()[].,:;*";

        private PageNumberTokens() {
        }

        /**
         * The first or last word of the line when it is an arabic number (up to 4 digits) or a roman numeral written
         * in one case; null when there is none. The number is returned as written.
         */
        static String candidate(String line) {
            List<String> words = new ArrayList<>();
            for (String word : line.strip().split("\\s+")) {
                String trimmed = trim(word);
                if (!trimmed.isEmpty()) {
                    words.add(trimmed);
                }
            }
            if (words.isEmpty()) {
                return null;
            }
            String first = words.get(0);
            String last = words.get(words.size() - 1);
            if (isNumber(last)) {
                return last;
            }
            return isNumber(first) ? first : null;
        }

        static boolean isNumber(String word) {
            if (ARABIC.matcher(word).matches()) {
                return true;
            }
            boolean lower = word.equals(word.toLowerCase(java.util.Locale.ROOT));
            boolean upper = word.equals(word.toUpperCase(java.util.Locale.ROOT));
            return (lower || upper) && word.length() <= 8 && ROMAN.matcher(word.toUpperCase(java.util.Locale.ROOT)).matches();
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
