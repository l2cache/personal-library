package com.personallibrary.processing.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.util.UUID;

import com.personallibrary.catalog.PageRange;
import com.personallibrary.processing.ProcessingService;
import com.personallibrary.processing.TocLocation;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.outline.PDDocumentOutline;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class TocLocationIT extends AbstractPipelineIT {

    @Autowired
    ProcessingService processing;

    @Test
    void tocAtBackDetected() throws Exception {
        UUID id = upload(TestBooks.contentsAtBack("toc-back-" + System.nanoTime(), 30));
        engine.runUntilIdle();

        TocLocation location = processing.tocLocation(bookId(id)).orElseThrow();
        assertThat(location.source()).isEqualTo(TocLocation.Source.SCORED);
        assertThat(location.ranges()).containsExactly(new PageRange(29, 30));
        assertThat(location.ambiguous()).isFalse();
        assertThat(location.candidates()).hasSize(1);
        assertThat(location.candidates().get(0).score()).isGreaterThan(0.6);
    }

    @Test
    void tocAtFrontDetectedAndProseOnlyBookHasNone() throws Exception {
        java.util.List<TestBooks.PageSpec> pages = new java.util.ArrayList<>();
        pages.add(TestBooks.PageSpec.of(null, "Title page", "Some Author"));
        pages.add(TestBooks.PageSpec.of(null, TestBooks.contents(true, 1, 14)));
        for (int p = 3; p <= 12; p++) {
            pages.add(TestBooks.PageSpec.of(null, TestBooks.prose(p)));
        }
        UUID front = upload(TestBooks.pdf("toc-front-" + System.nanoTime(), pages));
        UUID none = upload(TestBooks.numbered("toc-none-" + System.nanoTime(), 12, 0));
        engine.runUntilIdle();

        assertThat(processing.tocLocation(bookId(front)).orElseThrow().ranges()).containsExactly(new PageRange(2, 2));
        TocLocation noneLocation = processing.tocLocation(bookId(none)).orElseThrow();
        assertThat(noneLocation.source()).isEqualTo(TocLocation.Source.NONE);
        assertThat(noneLocation.ranges()).isEmpty();
    }

    @Test
    void userTocPagesOverrideDetection() throws Exception {
        // the contents are really on pages 29-30, the owner says 3-4: the owner wins, the scorer does not run
        UUID id = upload(TestBooks.contentsAtBack("toc-user-" + System.nanoTime(), 30), "\"tocPages\":\"3-4\"");
        engine.runUntilIdle();

        TocLocation location = processing.tocLocation(bookId(id)).orElseThrow();
        assertThat(location.source()).isEqualTo(TocLocation.Source.USER);
        assertThat(location.ranges()).containsExactly(new PageRange(3, 4));
        assertThat(location.candidates()).isEmpty();
    }

    @Test
    void aUsableOutlineIsUsedWhenNoPagesAreGiven() throws Exception {
        UUID id = upload(outlined("toc-outline-" + System.nanoTime(), 3));
        UUID thin = upload(outlined("toc-thin-" + System.nanoTime(), 2));
        engine.runUntilIdle();

        TocLocation location = processing.tocLocation(bookId(id)).orElseThrow();
        assertThat(location.source()).isEqualTo(TocLocation.Source.OUTLINE);
        assertThat(location.ranges()).isEmpty();
        // two top-level entries are not a table of contents
        assertThat(processing.tocLocation(bookId(thin)).orElseThrow().source()).isEqualTo(TocLocation.Source.NONE);
    }

    private static byte[] outlined(String marker, int entries) throws Exception {
        try (PDDocument document = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            for (int i = 0; i < 6; i++) {
                document.addPage(new PDPage());
            }
            PDDocumentOutline outline = new PDDocumentOutline();
            document.getDocumentCatalog().setDocumentOutline(outline);
            for (int i = 0; i < entries; i++) {
                PDOutlineItem item = new PDOutlineItem();
                item.setTitle("Chapter " + (i + 1));
                outline.addLast(item);
            }
            document.getDocumentInformation().setSubject(marker);
            document.save(out);
            return out.toByteArray();
        }
    }
}
