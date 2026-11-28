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

    /**
     * True when there is enough to identify the book from: a page of text, a document title, or (without any text) the
     * rendered cover. An empty answer to such evidence is a failed attempt, not a book that cannot be identified.
     */
    public boolean hasSubstantialEvidence() {
        boolean title = properties.title() != null && !properties.title().isBlank();
        return firstPagesText.length() + lastPagesText.length() >= 200 || title || (!hasTextLayer() && cover != null);
    }

    /** True when the first and last pages carry no text at all (a scan without text layer). */
    public boolean hasTextLayer() {
        return !firstPagesText.isBlank() || !lastPagesText.isBlank();
    }
}
