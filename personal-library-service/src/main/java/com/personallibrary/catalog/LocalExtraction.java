package com.personallibrary.catalog;

/**
 * What local, model-free processing reads from a PDF at upload: the document properties, whether it declares page
 * labels and an outline, the text of the first and last pages and the rendered first page.
 *
 * @param firstPagesText text of the first 6 pages (shorter when the PDF is shorter), possibly empty
 * @param lastPagesText  text of the last 4 pages that are not among the first ones, possibly empty
 * @param cover          page 1 rendered 600 px wide, null when rendering failed
 * @param thumbnail      page 1 rendered 200 px wide, null when rendering failed
 */
public record LocalExtraction(PdfProperties properties, boolean hasPageLabels, boolean hasOutline,
        String firstPagesText, String lastPagesText, Image cover, Image thumbnail) {

    /** The PDF info dictionary; values may be null. */
    public record PdfProperties(String title, String author, String subject, String keywords, String creator,
            String producer) {
    }

    /** An encoded image (PNG). */
    public record Image(String contentType, int width, int height, byte[] data) {
    }

    /** True when the first and last pages carry no text at all (a scan without text layer). */
    public boolean hasTextLayer() {
        return !firstPagesText.isBlank() || !lastPagesText.isBlank();
    }
}
