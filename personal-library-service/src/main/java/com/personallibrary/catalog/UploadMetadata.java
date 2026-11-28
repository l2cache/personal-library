package com.personallibrary.catalog;

import java.util.ArrayList;
import java.util.List;

import com.personallibrary.catalog.UploadRejectedException.Reason;

/**
 * What the owner supplies with an upload besides the file. Blank values count as not supplied.
 *
 * @param title        used as given; with the authors it skips model identification
 * @param authors      used as given, in order
 * @param tocPages     page ranges of the table of contents, as {@code "5-8,12"}; validated against the page count
 * @param tags         user tags, attached with source {@code USER}
 * @param indexingMode {@code SYNC} when absent
 */
public record UploadMetadata(String title, List<String> authors, String tocPages, List<String> tags,
        IndexingMode indexingMode) {

    public static final UploadMetadata NONE = new UploadMetadata(null, List.of(), null, List.of(), null);

    public UploadMetadata {
        title = blankToNull(title);
        authors = nonBlank(authors);
        tocPages = blankToNull(tocPages);
        tags = nonBlank(tags);
        indexingMode = indexingMode == null ? IndexingMode.SYNC : indexingMode;
    }

    /** The page ranges; {@code UPLOAD_INVALID_METADATA} when the text is malformed. */
    public List<PageRange> tocRanges() {
        try {
            return PageRange.parse(tocPages);
        } catch (IllegalArgumentException e) {
            throw invalid("TOC pages: " + e.getMessage());
        }
    }

    /** Checks the ranges against the page count of the uploaded PDF. */
    public List<PageRange> tocRanges(int pageCount) {
        List<PageRange> ranges = tocRanges();
        for (PageRange range : ranges) {
            if (range.to() > pageCount) {
                throw invalid("TOC pages: page " + range.to() + " is beyond the last page (" + pageCount + ")");
            }
        }
        return ranges;
    }

    public static UploadRejectedException invalid(String message) {
        return new UploadRejectedException(Reason.INVALID_METADATA, message);
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }

    private static List<String> nonBlank(List<String> values) {
        List<String> result = new ArrayList<>();
        if (values != null) {
            for (String value : values) {
                if (value != null && !value.isBlank()) {
                    result.add(value.strip());
                }
            }
        }
        return List.copyOf(result);
    }
}
