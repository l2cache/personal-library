package com.personallibrary.processing.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.channels.ClosedChannelException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import com.personallibrary.processing.internal.PdfTextExtractor.PageText;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TextExtractionDeterminismTest {

    private final PdfTextExtractor extractor = new PdfTextExtractor();

    private List<PageText> extract(Path pdf) throws IOException {
        List<PageText> pages = new ArrayList<>();
        extractor.extract(pdf, () -> { }, pages::add);
        return pages;
    }

    @Test
    void sameFileGivesSameTextAndSameOffsetsTwice(@TempDir Path dir) throws IOException {
        Path pdf = dir.resolve("b.pdf");
        Files.write(pdf, TestBooks.numbered("determinism", 12, 2));

        List<PageText> first = extract(pdf);
        List<PageText> second = extract(pdf);

        assertThat(first).hasSize(12).isEqualTo(second);
        assertThat(offsets(first)).isEqualTo(offsets(second));
        assertThat(PdfTextExtractor.EXTRACTOR_VERSION).startsWith("pdfbox-");
    }

    @Test
    void readsFooterAndHeaderNumbersFromTheMargins(@TempDir Path dir) throws IOException {
        Path pdf = dir.resolve("b.pdf");
        Files.write(pdf, TestBooks.pdf("margins", List.of(
                new TestBooks.PageSpec(List.of("Body text of the page, plenty of words"), "Running title 14", "xii"),
                TestBooks.PageSpec.of(null, "Body only"))));

        List<PageText> pages = extract(pdf);

        assertThat(pages.get(0).headerTokens()).containsExactly("14");
        assertThat(pages.get(0).footerTokens()).containsExactly("xii");
        assertThat(pages.get(0).text()).contains("Body text of the page");
        assertThat(pages.get(1).headerTokens()).isEmpty();
        assertThat(pages.get(1).footerTokens()).isEmpty();
    }

    @Test
    void pageNumberCandidatesAreNumbersAtTheEdgeOfALine() {
        assertThat(PdfTextExtractor.PageNumberTokens.candidates("- 12 -")).containsExactly("12");
        assertThat(PdfTextExtractor.PageNumberTokens.candidates("Chapter 3 Aggregates 45")).containsExactly("45");
        assertThat(PdfTextExtractor.PageNumberTokens.candidates("7 Chapter title")).containsExactly("7");
        assertThat(PdfTextExtractor.PageNumberTokens.candidates("xiv")).containsExactly("xiv");
        assertThat(PdfTextExtractor.PageNumberTokens.candidates("Mixed Case")).isEmpty();
        assertThat(PdfTextExtractor.PageNumberTokens.candidates("Just words")).isEmpty();
        assertThat(PdfTextExtractor.PageNumberTokens.candidates("12345")).isEmpty();
        // a spread's margin carries two numbers: both are candidates, the fitter finds no consistent sequence
        assertThat(PdfTextExtractor.PageNumberTokens.candidates("24 25")).containsExactlyInAnyOrder("25", "24");
    }

    @Test
    void footnotesAndTheRealFooterBothBecomeCandidatesNearestTheEdgeFirst(@TempDir Path dir) throws IOException {
        Path pdf = dir.resolve("b.pdf");
        Files.write(pdf, TestBooks.placedPdf("footnote", List.of(List.of(
                new TestBooks.Placed(72, 700, 11, "Body text of the page with enough words to count"),
                new TestBooks.Placed(72, 62, 8, "1 See Smith, Domain Design, p. 107"),
                new TestBooks.Placed(300, 30, 9, "42")))));

        PageText page = extract(pdf).get(0);

        assertThat(page.footerTokens()).containsExactly("42", "107", "1");
    }

    @Test
    void dehyphenationJoinsWordsBrokenAtLineEnds() {
        assertThat(PdfTextExtractor.dehyphenate("an inter-\nnational text")).isEqualTo("an international text");
        assertThat(PdfTextExtractor.dehyphenate("Part A-\nB stays")).isEqualTo("Part A-\nB stays");
        assertThat(PdfTextExtractor.dehyphenate("range 10-\n20")).isEqualTo("range 10-\n20");
        assertThat(PdfTextExtractor.dehyphenate("soft­hyphen")).isEqualTo("softhyphen");
        assertThat(PdfTextExtractor.dehyphenate("dash -\nlower")).isEqualTo("dash -\nlower");
    }

    @Test
    void ioFailuresOfTheFileAreSystemFailuresNotPageFailures() {
        assertThat(PdfTextExtractor.isSystemFailure(new ClosedChannelException())).isTrue();
        assertThat(PdfTextExtractor.isSystemFailure(new IOException("x", new ClosedChannelException()))).isTrue();
        assertThat(PdfTextExtractor.isSystemFailure(new InterruptedIOException())).isTrue();
        assertThat(PdfTextExtractor.isSystemFailure(new IOException("Missing root object"))).isFalse();
        assertThat(PdfTextExtractor.isSystemFailure(new IllegalStateException("bad content stream"))).isFalse();
    }

    @Test
    void extractionStopsWhenTheCheckpointThrows(@TempDir Path dir) throws IOException {
        Path pdf = dir.resolve("b.pdf");
        Files.write(pdf, TestBooks.numbered("cancel", 6, 0));
        List<PageText> seen = new ArrayList<>();
        int[] checks = {0};

        assertThrows(IllegalStateException.class, () -> extractor.extract(pdf, () -> {
            if (++checks[0] == 3) {
                throw new IllegalStateException("cancelled");
            }
        }, seen::add));

        assertThat(seen).hasSize(2);
    }

    @Test
    void anInterruptedThreadStopsTheExtraction(@TempDir Path dir) throws IOException {
        Path pdf = dir.resolve("b.pdf");
        Files.write(pdf, TestBooks.numbered("interrupt", 6, 0));
        List<PageText> seen = new ArrayList<>();
        Thread.currentThread().interrupt();
        try {
            IOException e = assertThrows(IOException.class, () -> extractor.extract(pdf, () -> { }, seen::add));
            assertThat(PdfTextExtractor.isSystemFailure(e)).isTrue();
        } finally {
            Thread.interrupted();
        }
        assertThat(seen).isEmpty();
    }

    @Test
    void aMissingFileFailsTheExtractionInsteadOfYieldingEmptyPages(@TempDir Path dir) {
        assertThrows(IOException.class, () -> extractor.extract(dir.resolve("gone.pdf"), () -> { }, page -> { }));
    }

    @Test
    void aBookWithManyFailedPagesIsNotStoredButAFewFailuresAre() {
        assertThat(ExtractTextStage.tooManyFailures(3, 20)).isTrue();
        assertThat(ExtractTextStage.tooManyFailures(2, 20)).isFalse();
        assertThat(ExtractTextStage.tooManyFailures(3, 100)).isFalse();
    }

    @Test
    void normalisationRemovesWhatPostgresRejects() {
        assertThat(PdfTextExtractor.normalise("a\u0000b\r\nc\rd \n")).isEqualTo("ab\nc\nd");
        assertThat(PdfTextExtractor.normalise("x\uD800y")).isEqualTo("x�y");
    }

    /** Offsets are code points: a page of astral characters is as long as its code points, not its UTF-16 units. */
    private static List<List<Long>> offsets(List<PageText> pages) {
        List<List<Long>> result = new ArrayList<>();
        long offset = 0;
        for (PageText page : pages) {
            long length = page.text().codePointCount(0, page.text().length());
            result.add(List.of(offset, offset + length));
            offset += length + 1;
        }
        return result;
    }
}
