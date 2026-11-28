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
 * Reading order of multi-column pages. The fixtures are drawn line by line across the columns (the worst case for a
 * purely geometric sort, which interleaves the columns), so only the layout analysis can produce the column order.
 */
class ReadingOrderTest {

    private final PdfTextExtractor extractor = new PdfTextExtractor();

    private String text(Path dir, List<Placed> runs) throws IOException {
        Path pdf = dir.resolve("p.pdf");
        Files.write(pdf, TestBooks.placedPdf("order", List.of(runs)));
        List<PageText> pages = new ArrayList<>();
        extractor.extract(pdf, () -> { }, pages::add);
        return pages.get(0).text();
    }

    private static void inOrder(String text, String... markers) {
        int previous = -1;
        for (String marker : markers) {
            int at = text.indexOf(marker);
            assertThat(at).as("%s in%n%s", marker, text).isGreaterThan(previous);
            previous = at;
        }
    }

    private static List<Placed> columns(List<Placed> runs, float[] xs, float top, int lines, String[] names) {
        for (int line = 0; line < lines; line++) {
            for (int c = 0; c < xs.length; c++) {
                runs.add(new Placed(xs[c], top - 20 * line, 11, names[c] + " column line " + (line + 1) + " text"));
            }
        }
        return runs;
    }

    @Test
    void twoColumnsAreReadColumnByColumn(@TempDir Path dir) throws IOException {
        List<Placed> runs = columns(new ArrayList<>(), new float[] {72, 330}, 700, 8, new String[] {"Left", "Right"});

        String text = text(dir, runs);

        inOrder(text, "Left column line 1", "Left column line 2", "Left column line 8", "Right column line 1",
                "Right column line 2", "Right column line 8");
    }

    @Test
    void threeColumnsAreReadLeftToRight(@TempDir Path dir) throws IOException {
        List<Placed> runs = columns(new ArrayList<>(), new float[] {50, 230, 410}, 700, 6,
                new String[] {"First", "Second", "Third"});

        String text = text(dir, runs);

        inOrder(text, "First column line 1", "First column line 6", "Second column line 1", "Second column line 6",
                "Third column line 1", "Third column line 6");
    }

    @Test
    void aFullWidthHeadingComesBeforeTheColumnsBelowIt(@TempDir Path dir) throws IOException {
        List<Placed> runs = new ArrayList<>();
        runs.add(new Placed(72, 700, 16, "A heading that spans the full width of the text area"));
        columns(runs, new float[] {72, 330}, 640, 7, new String[] {"Left", "Right"});

        String text = text(dir, runs);

        inOrder(text, "A heading that spans", "Left column line 1", "Left column line 7", "Right column line 1",
                "Right column line 7");
    }

    @Test
    void aSidebarIsReadAfterTheBodyItSitsBeside(@TempDir Path dir) throws IOException {
        List<Placed> runs = new ArrayList<>();
        for (int line = 0; line < 9; line++) {
            runs.add(new Placed(72, 700 - 20 * line, 11, "Body line " + (line + 1) + " of the main running text"));
            if (line < 4) {
                runs.add(new Placed(440, 700 - 20 * line, 9, "Sidebar " + (line + 1) + " note"));
            }
        }

        String text = text(dir, runs);

        inOrder(text, "Body line 1", "Body line 5", "Body line 9", "Sidebar 1", "Sidebar 4");
    }

    @Test
    void aSingleColumnKeepsItsLineOrderAndIsNotSplit(@TempDir Path dir) throws IOException {
        List<Placed> runs = new ArrayList<>();
        for (int line = 0; line < 10; line++) {
            runs.add(new Placed(72, 700 - 20 * line, 11, "Line " + (line + 1) + " of a plain page with a few words"));
        }

        String text = text(dir, runs);

        inOrder(text, "Line 1 ", "Line 2 ", "Line 5 ", "Line 10 ");
    }

    @Test
    void marginLinesAreReadFirstAndLast(@TempDir Path dir) throws IOException {
        List<Placed> runs = new ArrayList<>(columns(new ArrayList<>(), new float[] {72, 330}, 700, 3,
                new String[] {"Left", "Right"}));
        runs.add(new Placed(300, 30, 9, "42"));
        runs.add(new Placed(72, 770, 9, "Running title"));

        String text = text(dir, runs);

        inOrder(text, "Running title", "Left column line 1", "Right column line 3", "42");
    }
}
