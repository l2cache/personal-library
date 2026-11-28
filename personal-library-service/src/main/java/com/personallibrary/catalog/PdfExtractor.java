package com.personallibrary.catalog;

import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Path;

import javax.imageio.ImageIO;

import com.personallibrary.catalog.LocalExtraction.Image;
import com.personallibrary.catalog.LocalExtraction.PdfProperties;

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

/**
 * Local extraction without a model, from a local copy of the PDF opened with a temp-file-only stream cache. A page
 * that cannot be read or rendered never fails the upload: the corresponding part is empty or missing.
 */
@Component
class PdfExtractor {

    static final int FIRST_PAGES = 6;
    static final int LAST_PAGES = 4;
    static final int COVER_WIDTH = 600;
    static final int THUMBNAIL_WIDTH = 200;
    /** Upper bound of the text kept per block; enough for a title page, copyright page and contents. */
    static final int MAX_TEXT_CHARS = 12_000;

    private static final Logger log = LoggerFactory.getLogger(PdfExtractor.class);

    LocalExtraction extract(Path pdf) throws IOException {
        try (PDDocument document = Loader.loadPDF(new RandomAccessReadBufferedFile(pdf.toFile()), "", null, null,
                IOUtils.createTempFileOnlyStreamCache())) {
            int pages = document.getNumberOfPages();
            PDDocumentInformation info = document.getDocumentInformation();
            PdfProperties properties = new PdfProperties(info.getTitle(), info.getAuthor(), info.getSubject(),
                    info.getKeywords(), info.getCreator(), info.getProducer());
            PDDocumentCatalog catalog = document.getDocumentCatalog();
            boolean labels = catalog.getCOSObject().containsKey(COSName.PAGE_LABELS);
            boolean outline = catalog.getDocumentOutline() != null
                    && catalog.getDocumentOutline().getFirstChild() != null;

            int firstEnd = Math.min(FIRST_PAGES, pages);
            String first = text(document, 1, firstEnd);
            int lastStart = Math.max(firstEnd + 1, pages - LAST_PAGES + 1);
            String last = lastStart <= pages ? text(document, lastStart, pages) : "";

            Image cover = null;
            Image thumbnail = null;
            try {
                BufferedImage page = render(document);
                cover = encode(page);
                thumbnail = encode(scaleTo(page, THUMBNAIL_WIDTH));
            } catch (IOException | RuntimeException e) {
                log.warn("The first page of {} could not be rendered, the book gets no cover: {}", pdf.getFileName(),
                        e.toString());
            }
            return new LocalExtraction(properties, labels, outline, first, last, cover, thumbnail);
        }
    }

    private static String text(PDDocument document, int from, int to) {
        try {
            PDFTextStripper stripper = new PDFTextStripper();
            stripper.setStartPage(from);
            stripper.setEndPage(to);
            String text = stripper.getText(document).strip();
            return text.length() > MAX_TEXT_CHARS ? text.substring(0, MAX_TEXT_CHARS) : text;
        } catch (IOException | RuntimeException e) {
            log.warn("The text of pages {}-{} could not be read: {}", from, to, e.toString());
            return "";
        }
    }

    /** Page 1 at {@value #COVER_WIDTH} px wide (the crop box decides the width, rotation included). */
    private static BufferedImage render(PDDocument document) throws IOException {
        PDPage page = document.getPage(0);
        PDRectangle box = page.getCropBox();
        int rotation = Math.floorMod(page.getRotation(), 360);
        float width = rotation == 90 || rotation == 270 ? box.getHeight() : box.getWidth();
        float scale = width > 0 ? COVER_WIDTH / width : 1f;
        return new PDFRenderer(document).renderImage(0, scale, ImageType.RGB);
    }

    private static BufferedImage scaleTo(BufferedImage source, int width) {
        int height = Math.max(1, Math.round(source.getHeight() * (width / (float) source.getWidth())));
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
