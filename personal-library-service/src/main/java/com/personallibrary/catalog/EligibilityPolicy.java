package com.personallibrary.catalog;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystemException;
import java.nio.file.Path;
import java.util.Locale;

import com.personallibrary.catalog.UploadRejectedException.Reason;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.io.IOUtils;
import org.apache.pdfbox.io.RandomAccessReadBufferedFile;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException;
import org.springframework.stereotype.Component;

/**
 * Decides whether an uploaded file may enter the library. Limits come from {@link UploadProperties} and are inclusive.
 */
@Component
public class EligibilityPolicy {

    /** Every PDF starts with these bytes. */
    public static final byte[] MAGIC = "%PDF-".getBytes(StandardCharsets.US_ASCII);

    private final UploadProperties limits;

    public EligibilityPolicy(UploadProperties limits) {
        this.limits = limits;
    }

    public long maxBytes() {
        return limits.maxBytes();
    }

    /** Accepts PDF types and the generic binary type browsers send for unknown extensions; the magic decides. */
    public void checkContentType(String contentType) {
        if (contentType == null || contentType.isBlank()) {
            return;
        }
        String type = contentType.split(";")[0].trim().toLowerCase(Locale.ROOT);
        if (!type.equals("application/pdf") && !type.equals("application/x-pdf")
                && !type.equals("application/octet-stream")) {
            throw new UploadRejectedException(Reason.NOT_PDF, "Only PDF files can be uploaded (received " + type + ")");
        }
    }

    public void checkSize(long bytes) {
        if (bytes > limits.maxBytes()) {
            throw tooLarge();
        }
    }

    public UploadRejectedException tooLarge() {
        return new UploadRejectedException(Reason.TOO_LARGE,
                "The file is larger than the limit of " + limits.maxBytes() + " bytes");
    }

    public void checkMagic(byte[] head, int length) {
        if (length < MAGIC.length) {
            throw notPdf();
        }
        for (int i = 0; i < MAGIC.length; i++) {
            if (head[i] != MAGIC[i]) {
                throw notPdf();
            }
        }
    }

    public void checkPageCount(int pages) {
        if (pages > limits.maxPages()) {
            throw new UploadRejectedException(Reason.TOO_MANY_PAGES,
                    "The PDF has " + pages + " pages; the limit is " + limits.maxPages());
        }
    }

    /**
     * Opens the PDF from a local file (temp-file-only stream cache, so memory stays small), rejects it when a user
     * password is required and returns its page count. A PDF protected only by an owner password opens without a
     * password and is accepted. A malformed PDF is rejected as {@code UPLOAD_NOT_PDF}; a failure to read the local
     * file itself is rethrown.
     */
    public int inspect(Path pdf) throws IOException {
        try (PDDocument document = Loader.loadPDF(new RandomAccessReadBufferedFile(pdf.toFile()), "", null, null,
                IOUtils.createTempFileOnlyStreamCache())) {
            int pages = document.getNumberOfPages();
            checkPageCount(pages);
            if (pages < 1) {
                throw new UploadRejectedException(Reason.NOT_PDF, "The PDF has no pages");
            }
            return pages;
        } catch (InvalidPasswordException e) {
            throw new UploadRejectedException(Reason.ENCRYPTED, "The PDF is protected by a password");
        } catch (FileSystemException | FileNotFoundException e) {
            throw e; // the local copy cannot be read: a server problem, not a bad upload
        } catch (IOException e) {
            throw notPdf(); // PDFBox signals malformed structure with plain IOExceptions
        }
    }

    public static UploadRejectedException notPdf() {
        return new UploadRejectedException(Reason.NOT_PDF, "The file is not a readable PDF");
    }
}
