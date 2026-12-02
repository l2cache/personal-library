package com.personallibrary.catalog;

import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Path;

import javax.imageio.ImageIO;

import com.personallibrary.catalog.LocalExtraction.Image;
import com.personallibrary.catalog.LocalExtraction.PdfProperties;
import com.personallibrary.shared.PdfText;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.io.IOUtils;
import org.apache.pdfbox.io.RandomAccessReadBufferedFile;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDDocumentCatalog;
import org.apache.pdfbox.pdmodel.PDDocumentInformation;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.rendering.ImageType;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.apache.pdfbox.text.PDFTextStripper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import com.personallibrary.shared.SafeText;

/**
 * Local extraction without a model, from a local copy of the PDF opened with a temp-file-only stream cache. A page
 * that cannot be read or rendered never fails the upload: the corresponding part is empty or missing.
 */
@Component
class PdfExtractor {

    static final int FIRST_PAGES = 6;
    static final int LAST_PAGES = 4;
    static final int COVER_WIDTH = 600;
    /** A page is rendered into at most {@value #COVER_WIDTH} x {@value #COVER_MAX_HEIGHT} px, whatever its shape. */
    static final int COVER_MAX_HEIGHT = 1200;
    static final int THUMBNAIL_WIDTH = 200;
    static final int THUMBNAIL_MAX_HEIGHT = 400;
    /** Upper bound of the text kept per block; enough for a title page, copyright page and contents. */
    static final int MAX_TEXT_CHARS = 12_000;

    private static final Logger log = LoggerFactory.getLogger(PdfExtractor.class);

    LocalExtraction extract(Path pdf) throws IOException {
        try (PDDocument document = Loader.loadPDF(new RandomAccessReadBufferedFile(pdf.toFile()), "", null, null,
                IOUtils.createTempFileOnlyStreamCache())) {
            int pages = document.getNumberOfPages();
            PDDocumentInformation info = document.getDocumentInformation();
            PdfProperties properties = new PdfProperties(PdfText.sanitise(info.getTitle()),
                    PdfText.sanitise(info.getAuthor()), PdfText.sanitise(info.getSubject()),
                    PdfText.sanitise(info.getKeywords()), PdfText.sanitise(info.getCreator()),
                    PdfText.sanitise(info.getProducer()));
            PDDocumentCatalog catalog = document.getDocumentCatalog();
            boolean labels = catalog.getCOSObject().containsKey(COSName.PAGE_LABELS);
            boolean outline = catalog.getDocumentOutline() != null
                    && catalog.getDocumentOutline().getFirstChild() != null;

            int firstEnd = Math.min(FIRST_PAGES, pages);
            String first = text(document, 1, firstEnd);
            int lastStart = Math.max(firstEnd + 1, pages - LAST_PAGES + 1);
            String last = lastStart <= pages ? text(document, lastStart, pages) : "";

            Covers covers = covers(document, pdf);
            return new LocalExtraction(properties, labels, outline, first, last, covers.cover(), covers.thumbnail());
        }
    }

    /** The cover and thumbnail of a PDF, null parts when page 1 could not be rendered. */
    record Covers(Image cover, Image thumbnail) {
    }

    /** Renders only the cover and thumbnail (the backfill for books catalogued without one). */
    Covers renderCovers(Path pdf) throws IOException {
        try (PDDocument document = Loader.loadPDF(new RandomAccessReadBufferedFile(pdf.toFile()), "", null, null,
                IOUtils.createTempFileOnlyStreamCache())) {
            return covers(document, pdf);
        }
    }

    private static Covers covers(PDDocument document, Path pdf) {
        try {
            BufferedImage page = render(document);
            return new Covers(encode(page), encode(fit(page, THUMBNAIL_WIDTH, THUMBNAIL_MAX_HEIGHT)));
        } catch (IOException | RuntimeException | OutOfMemoryError | LinkageError e) {
            // A page that cannot be rendered (no fonts, pathological size, broken content) only costs the cover.
            log.warn("The first page of {} could not be rendered, the book gets no cover: {}", pdf.getFileName(),
                    e.toString());
            return new Covers(null, null);
        }
    }

    private static String text(PDDocument document, int from, int to) {
        try {
            PDFTextStripper stripper = new PDFTextStripper();
            stripper.setStartPage(from);
            stripper.setEndPage(to);
            String text = PdfText.sanitise(stripper.getText(document)).strip();
            return SafeText.cut(text, MAX_TEXT_CHARS);
        } catch (IOException | RuntimeException e) {
            log.warn("The text of pages {}-{} could not be read: {}", from, to, e.toString());
            return "";
        }
    }

    /**
     * Page 1 scaled to fit {@value #COVER_WIDTH} x {@value #COVER_MAX_HEIGHT} px, keeping the aspect ratio (the crop
     * box decides the size, rotation included). The scale is computed before anything is allocated, so the image never
     * exceeds that bound, however long or wide the page is.
     */
    private static BufferedImage render(PDDocument document) throws IOException {
        PDPage page = document.getPage(0);
        PDRectangle box = page.getCropBox();
        int rotation = Math.floorMod(page.getRotation(), 360);
        float width = rotation == 90 || rotation == 270 ? box.getHeight() : box.getWidth();
        float height = rotation == 90 || rotation == 270 ? box.getWidth() : box.getHeight();
        if (!(width > 0) || !(height > 0) || Float.isInfinite(width) || Float.isInfinite(height)) {
            throw new IOException("The first page has no usable size: " + width + " x " + height + " pt");
        }
        float scale = Math.min(COVER_WIDTH / width, COVER_MAX_HEIGHT / height);
        return new PDFRenderer(document).renderImage(0, scale, ImageType.RGB);
    }

    /** The image scaled down (never up) to fit the box, aspect ratio kept, at least 1 px each way. */
    private static BufferedImage fit(BufferedImage source, int maxWidth, int maxHeight) {
        double factor = Math.min(1.0, Math.min(maxWidth / (double) source.getWidth(),
                maxHeight / (double) source.getHeight()));
        if (factor >= 1.0) {
            return source;
        }
        int width = Math.max(1, (int) Math.round(source.getWidth() * factor));
        int height = Math.max(1, (int) Math.round(source.getHeight() * factor));
        BufferedImage target = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        var g = target.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            g.drawImage(source.getScaledInstance(width, height, java.awt.Image.SCALE_AREA_AVERAGING), 0, 0, null);
        } finally {
            g.dispose();
        }
        return target;
    }

    private static Image encode(BufferedImage image) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        if (!ImageIO.write(image, "png", out)) {
            throw new IOException("No PNG writer");
        }
        return new Image("image/png", image.getWidth(), image.getHeight(), out.toByteArray());
    }
}
