package com.personallibrary.processing.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import com.personallibrary.processing.internal.PdfTextExtractor.PageText;
import com.personallibrary.processing.internal.TestBooks.Placed;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A heading in a larger font that sits right above body text must stay on a line of its own: the section mapper finds a
 * section by the line that starts with its title, so a heading glued to the body line below it cannot be found.
 */
class HeadingLineBreakTest {

    private final PdfTextExtractor extractor = new PdfTextExtractor();

    private String text(Path dir, List<Placed> runs) throws IOException {
        Path pdf = dir.resolve("p.pdf");
        Files.write(pdf, TestBooks.placedPdf("headings", List.of(runs)));
        List<PageText> pages = new ArrayList<>();
        extractor.extract(pdf, () -> { }, pages::add);
        return pages.get(0).text();
    }

    private static void body(List<Placed> runs, float top, int lines, String name) {
        for (int i = 0; i < lines; i++) {
            runs.add(new Placed(72, top - 14 * i, 11, name + " body line " + (i + 1) + " of running text"));
        }
    }

    @Test
    void aHeadingInTheTopMarginIsNotGluedToTheBodyBelowIt(@TempDir Path dir) throws IOException {
        List<Placed> runs = new ArrayList<>();
        runs.add(new Placed(72, 780, 20, "Test Automation"));
        body(runs, 740, 6, "First");

        assertThat(text(dir, runs).lines().toList()).contains("Test Automation");
    }

    @Test
    void headingsBetweenParagraphsAreLinesOfTheirOwn(@TempDir Path dir) throws IOException {
        List<Placed> runs = new ArrayList<>();
        runs.add(new Placed(72, 700, 18, "Software testing"));
        body(runs, 676, 3, "First");
        runs.add(new Placed(72, 610, 18, "Unit tests"));
        body(runs, 586, 3, "Second");
        runs.add(new Placed(72, 520, 18, "Integration tests"));
        body(runs, 496, 3, "Third");

        assertThat(text(dir, runs).lines().toList()).contains("Software testing", "Unit tests",
                "Integration tests");
    }

    @Test
    void aHeadingSetCloseAboveItsBodyIsALineOfItsOwn(@TempDir Path dir) throws IOException {
        List<Placed> runs = new ArrayList<>();
        runs.add(new Placed(72, 700, 24, "Memory systems"));
        body(runs, 682, 4, "First");

        assertThat(text(dir, runs).lines().toList()).contains("Memory systems");
    }
}
