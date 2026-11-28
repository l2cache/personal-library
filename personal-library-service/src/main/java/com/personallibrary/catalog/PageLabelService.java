package com.personallibrary.catalog;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import com.personallibrary.shared.BookId;
import com.personallibrary.storage.CacheDirectory;
import com.personallibrary.storage.PdfLocalCopy;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.io.IOUtils;
import org.apache.pdfbox.io.RandomAccessReadBufferedFile;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.common.PDPageLabels;
import org.springframework.stereotype.Service;

/** Reads the printed page labels a PDF declares itself (no inference). */
@Service
public class PageLabelService {

    private final BookService books;
    private final CacheDirectory cache;

    PageLabelService(BookService books, CacheDirectory cache) {
        this.books = books;
        this.cache = cache;
    }

    /** @throws com.personallibrary.shared.ApiException {@code BOOK_NOT_FOUND} (404) */
    public PageLabels get(BookId id) {
        var entry = books.get(id);
        try (PdfLocalCopy copy = cache.openPdf(entry.book().pdfBlobId());
                PDDocument document = Loader.loadPDF(new RandomAccessReadBufferedFile(copy.path().toFile()), "",
                        null, null, IOUtils.createTempFileOnlyStreamCache())) {
            return read(document, entry.book().pageCount());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static PageLabels read(PDDocument document, int pageCount) throws IOException {
        PDPageLabels labels = document.getDocumentCatalog().getPageLabels();
        if (labels == null) {
            return none(pageCount);
        }
        String[] byIndex = labels.getLabelsByPageIndices();
        List<String> result = new ArrayList<>(Arrays.asList(Arrays.copyOf(byIndex, pageCount)));
        boolean any = result.stream().anyMatch(label -> label != null && !label.isEmpty());
        if (!any) {
            return none(pageCount);
        }
        result.replaceAll(label -> label == null || label.isEmpty() ? null : label);
        return new PageLabels(PageLabelSource.PDF_PAGE_LABELS, Collections.unmodifiableList(result));
    }

    private static PageLabels none(int pageCount) {
        return new PageLabels(PageLabelSource.NONE, Collections.nCopies(pageCount, null));
    }
}
