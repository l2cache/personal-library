package com.personallibrary.processing.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import com.personallibrary.processing.internal.GlyphAlignment.Rect;
import com.personallibrary.processing.internal.PdfTextExtractor.PageGeometry;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Highlight geometry against the pixels PDFBox draws: pages with a crop box that does not start at the origin and
 * every page rotation. The rectangle of a line must cover the ink of the line as the page is displayed (crop box,
 * rotation applied, origin at the top-left corner) and not much more.
 */
class HighlightGeometryTest {

    static final String LINE = "Highlight geometry check";
    static final float SCALE = 2f;

    @TempDir
    Path dir;

    /** Where a line starts in user space, so that it lies inside the crop box whatever the rotation. */
    private static double[] origin(int rotation) {
        return switch (rotation) {
            case 90 -> new double[] {120, 200};
            case 180 -> new double[] {420, 400};
            case 270 -> new double[] {300, 520};
            default -> new double[] {120, 300};
        };
    }

    /**
     * A page whose media box is 612 x 792 and crop box 50,100 + 400 x 500, turned by {@code rotation}. The lines are
     * written turned the other way, so that they read upright in the displayed page, 30 points apart.
     */
    private Path pdf(int rotation, String... lines) throws IOException {
        Path file = dir.resolve("p" + rotation + ".pdf");
        try (PDDocument document = new PDDocument()) {
            PDPage page = new PDPage(new PDRectangle(612, 792));
            page.setCropBox(new PDRectangle(50, 100, 400, 500));
            page.setRotation(rotation);
            document.addPage(page);
            PDType1Font font = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
            double theta = Math.toRadians(rotation);
            double[] start = origin(rotation);
            try (PDPageContentStream content = new PDPageContentStream(document, page)) {
                for (int k = 0; k < lines.length; k++) {
                    content.beginText();
                    content.setFont(font, 14);
                    content.setTextMatrix(org.apache.pdfbox.util.Matrix.getRotateInstance(theta,
                            (float) (start[0] + k * 30 * Math.sin(theta)), (float) (start[1] - k * 30 * Math.cos(theta))));
                    content.showText(lines[k]);
                    content.endText();
                }
            }
            document.save(file.toFile());
        }
        return file;
    }

    private static double[] ink(BufferedImage image) {
        int minX = Integer.MAX_VALUE;
        int minY = Integer.MAX_VALUE;
        int maxX = -1;
        int maxY = -1;
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) {
                int rgb = image.getRGB(x, y);
                int gray = ((rgb >> 16 & 255) + (rgb >> 8 & 255) + (rgb & 255)) / 3;
                if (gray < 128) {
                    minX = Math.min(minX, x);
                    minY = Math.min(minY, y);
                    maxX = Math.max(maxX, x);
                    maxY = Math.max(maxY, y);
                }
            }
        }
        return new double[] {(double) minX / image.getWidth(), (double) minY / image.getHeight(),
                (double) (maxX + 1) / image.getWidth(), (double) (maxY + 1) / image.getHeight()};
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 90, 180, 270})
    void theRectangleOfALineCoversTheInkOfTheLineWhateverTheRotationAndTheCropBox(int rotation) throws Exception {
        Path file = pdf(rotation, LINE);
        PageGeometry geometry = new PdfTextExtractor().geometry(file, Set.of(1)).get(0);
        boolean sideways = rotation % 180 != 0;
        assertThat(geometry.width()).isEqualTo(sideways ? 500 : 400);
        assertThat(geometry.height()).isEqualTo(sideways ? 400 : 500);
        assertThat(geometry.text()).isEqualTo(LINE);

        GlyphAlignment alignment = GlyphAlignment.of(geometry);
        assertThat(alignment.quality()).isEqualTo(1.0);
        List<Rect> rects = alignment.rectangles(0, alignment.codePointCount());
        assertThat(rects).hasSize(1);

        try (PDDocument document = Loader.loadPDF(file.toFile())) {
            BufferedImage image = new PDFRenderer(document).renderImage(0, SCALE);
            assertThat(image.getWidth()).isEqualTo((int) (geometry.width() * SCALE));
            double[] ink = ink(image);
            Rect r = rects.get(0);
            double tolerance = 0.004;
            assertThat(r.x()).as("left").isLessThanOrEqualTo(ink[0] + tolerance);
            assertThat(r.y()).as("top").isLessThanOrEqualTo(ink[1] + tolerance);
            assertThat(r.x() + r.width()).as("right").isGreaterThanOrEqualTo(ink[2] - tolerance);
            assertThat(r.y() + r.height()).as("bottom").isGreaterThanOrEqualTo(ink[3] - tolerance);
            // and not much more than the ink: at most a few points of padding around it
            assertThat(ink[0] - r.x()).as("left slack").isLessThan(0.02);
            assertThat(r.x() + r.width() - ink[2]).as("right slack").isLessThan(0.02);
            assertThat(ink[1] - r.y()).as("top slack").isLessThan(0.02);
            assertThat(r.y() + r.height() - ink[3]).as("bottom slack").isLessThan(0.02);
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 90, 180, 270})
    void aPassageOverTwoLinesGivesOneRectangleForEachLine(int rotation) throws Exception {
        Path file = pdf(rotation, "first line of the passage", "second line of it");
        PageGeometry geometry = new PdfTextExtractor().geometry(file, Set.of(1)).get(0);
        GlyphAlignment alignment = GlyphAlignment.of(geometry);

        int from = geometry.text().indexOf("line of the");
        int to = geometry.text().indexOf("second line") + "second line".length();
        List<Rect> rects = alignment.rectangles(from, to);

        assertThat(rects).hasSize(2);
        // the lines read upright in the displayed page: the second one is below the first, 30 points of 500 or 400
        assertThat(rects.get(1).y() - rects.get(0).y()).isGreaterThan(0.03);
        assertThat(rects.get(0).width()).isGreaterThan(rects.get(1).width() * 0.9);
    }
}
