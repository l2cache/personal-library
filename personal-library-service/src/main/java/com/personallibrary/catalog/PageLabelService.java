package com.personallibrary.catalog;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Deque;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Objects;
import java.util.Set;

import com.personallibrary.shared.BookId;
import com.personallibrary.shared.PdfText;
import com.personallibrary.storage.CacheDirectory;
import com.personallibrary.storage.PdfLocalCopy;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.cos.COSArray;
import org.apache.pdfbox.cos.COSBase;
import org.apache.pdfbox.cos.COSDictionary;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.cos.COSNumber;
import org.apache.pdfbox.io.IOUtils;
import org.apache.pdfbox.io.RandomAccessReadBufferedFile;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.common.PDPageLabels;
import org.springframework.stereotype.Service;

/** Reads the printed page labels a PDF declares itself (no inference). */
@Service
public class PageLabelService {

    private static final COSName PAGE_LABELS = COSName.getPDFName("PageLabels");

    private final BookService books;
    private final CacheDirectory cache;
    private final List<PageLabelProvider> providers;

    PageLabelService(BookService books, CacheDirectory cache, List<PageLabelProvider> providers) {
        this.books = books;
        this.cache = cache;
        this.providers = providers;
    }

    /**
     * The labels of the book: from the first {@link PageLabelProvider} that knows them (the processing pipeline's
     * stored, possibly inferred labels), otherwise the PDF's own.
     *
     * @throws com.personallibrary.shared.ApiException {@code BOOK_NOT_FOUND} (404)
     */
    public PageLabels get(BookId id) {
        int pageCount = books.get(id).book().pageCount();
        for (PageLabelProvider provider : providers) {
            var labels = provider.find(id, pageCount);
            if (labels.isPresent()) {
                return labels.get();
            }
        }
        return pdfLabels(id);
    }

    /**
     * The labels the PDF declares itself, read from the file (no inference).
     *
     * @throws com.personallibrary.shared.ApiException {@code BOOK_NOT_FOUND} (404)
     */
    public PageLabels pdfLabels(BookId id) {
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
        String[] byIndex;
        try {
            // PDFBox supplies a default decimal range when the tree yields nothing, which would invent labels 1..n
            // for a damaged tree; so the tree is checked first.
            if (!hasLabelEntry(document.getDocumentCatalog().getCOSObject().getDictionaryObject(PAGE_LABELS))) {
                return none(pageCount);
            }
            PDPageLabels labels = document.getDocumentCatalog().getPageLabels();
            if (labels == null) {
                return none(pageCount);
            }
            byIndex = labels.getLabelsByPageIndices();
        } catch (IOException | RuntimeException | StackOverflowError e) {
            // A damaged label tree (cycles, wrong types) must not fail the reader: the book simply has no labels.
            // PDFBox reports a cyclic /Kids tree as a StackOverflowError.
            return none(pageCount);
        }
        List<String> result = new ArrayList<>(Arrays.asList(Arrays.copyOf(byIndex, pageCount)));
        result.replaceAll(label -> {
            String clean = PdfText.sanitise(label);
            return clean == null || clean.isEmpty() ? null : clean;
        });
        if (result.stream().allMatch(Objects::isNull)) {
            return none(pageCount);
        }
        return new PageLabels(PageLabelSource.PDF_PAGE_LABELS, Collections.unmodifiableList(result));
    }

    /** Whether a number tree holds at least one (page index, label dictionary) pair; tolerates cycles. */
    private static boolean hasLabelEntry(COSBase root) {
        Set<COSBase> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        Deque<COSBase> pending = new ArrayDeque<>();
        pending.push(root);
        while (!pending.isEmpty()) {
            if (!(pending.pop() instanceof COSDictionary node) || !seen.add(node)) {
                continue;
            }
            if (node.getDictionaryObject(COSName.NUMS) instanceof COSArray nums) {
                for (int i = 0; i + 1 < nums.size(); i += 2) {
                    if (nums.getObject(i) instanceof COSNumber && nums.getObject(i + 1) instanceof COSDictionary) {
                        return true;
                    }
                }
            }
            if (node.getDictionaryObject(COSName.KIDS) instanceof COSArray kids) {
                for (int i = 0; i < kids.size(); i++) {
                    pending.push(kids.getObject(i));
                }
            }
        }
        return false;
    }

    private static PageLabels none(int pageCount) {
        return new PageLabels(PageLabelSource.NONE, Collections.nCopies(pageCount, null));
    }
}
