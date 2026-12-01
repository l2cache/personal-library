package com.personallibrary.catalog;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.common.PDPageLabelRange;
import org.apache.pdfbox.pdmodel.common.PDPageLabels;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Strings read from a PDF never carry NUL or other control characters into the domain. */
class PdfStringsTest {

    @TempDir
    Path dir;

    @Test
    void documentPropertiesAndPageLabelsAreSanitised() throws Exception {
        Path pdf = dir.resolve("b.pdf");
        try (PDDocument document = new PDDocument()) {
            document.addPage(new PDPage());
            document.addPage(new PDPage());
            document.getDocumentInformation().setTitle("JavaScript\u0000 and jQuery\u00ae\u0001");
            document.getDocumentInformation().setAuthor("A\u0000u\u0000t\u0000h\u0000o\u0000r\u0000");
            document.getDocumentInformation().setKeywords("k\u0007w");
            PDPageLabels labels = new PDPageLabels(document);
            PDPageLabelRange range = new PDPageLabelRange();
            range.setStyle(PDPageLabelRange.STYLE_DECIMAL);
            range.setPrefix("P\u0000-");
            labels.setLabelItem(0, range);
            document.getDocumentCatalog().setPageLabels(labels);
            document.save(pdf.toFile());
        }

        LocalExtraction extraction = new PdfExtractor().extract(pdf);
        assertThat(extraction.properties().title()).isEqualTo("JavaScript and jQuery\u00ae");
        assertThat(extraction.properties().author()).isEqualTo("Author");
        assertThat(extraction.properties().keywords()).isEqualTo("kw");

        try (PDDocument document = Loader.loadPDF(Files.readAllBytes(pdf))) {
            PageLabels labels = PageLabelService.read(document, 2);
            assertThat(labels.labels()).hasSize(2).allSatisfy(l -> assertThat(l).startsWith("P").doesNotContain("\u0000"));
        }
    }
}
