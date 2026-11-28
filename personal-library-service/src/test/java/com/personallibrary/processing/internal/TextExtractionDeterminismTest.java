package com.personallibrary.processing.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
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
        extractor.extract(pdf, pages::add);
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

        assertThat(pages.get(0).headerToken()).isEqualTo("14");
        assertThat(pages.get(0).footerToken()).isEqualTo("xii");
        assertThat(pages.get(0).text()).contains("Body text of the page");
        assertThat(pages.get(1).headerToken()).isNull();
        assertThat(pages.get(1).footerToken()).isNull();
    }

    @Test
    void pageNumberCandidatesAreNumbersAtTheEdgeOfALine() {
        assertThat(PdfTextExtractor.PageNumberTokens.candidate("- 12 -")).isEqualTo("12");
        assertThat(PdfTextExtractor.PageNumberTokens.candidate("Chapter 3 Aggregates 45")).isEqualTo("45");
        assertThat(PdfTextExtractor.PageNumberTokens.candidate("7 Chapter title")).isEqualTo("7");
        assertThat(PdfTextExtractor.PageNumberTokens.candidate("xiv")).isEqualTo("xiv");
        assertThat(PdfTextExtractor.PageNumberTokens.candidate("Mixed Case")).isNull();
        assertThat(PdfTextExtractor.PageNumberTokens.candidate("Just words")).isNull();
        assertThat(PdfTextExtractor.PageNumberTokens.candidate("12345")).isNull();
    }

    @Test
    void normalisationRemovesWhatPostgresRejects() {
        assertThat(PdfTextExtractor.normalise("a\u0000b\r\nc\rd \n")).isEqualTo("ab\nc\nd");
        assertThat(PdfTextExtractor.normalise("x\uD800y")).isEqualTo("x�y");
    }

    private static List<List<Long>> offsets(List<PageText> pages) {
        List<List<Long>> result = new ArrayList<>();
        long offset = 0;
        for (PageText page : pages) {
            result.add(List.of(offset, offset + page.text().length()));
            offset += page.text().length() + 1;
        }
        return result;
    }
}
