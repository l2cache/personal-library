package com.personallibrary.catalog.web;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.util.List;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.personallibrary.catalog.Book;
import com.personallibrary.catalog.BookPatch;
import com.personallibrary.catalog.BookService;
import com.personallibrary.catalog.BookService.BookWithFile;
import com.personallibrary.catalog.IndexingMode;
import com.personallibrary.catalog.PageLabelService;
import com.personallibrary.catalog.UploadRejectedException;
import com.personallibrary.catalog.UploadRejectedException.Reason;
import com.personallibrary.catalog.UploadMetadata;
import com.personallibrary.catalog.UploadService;
import com.personallibrary.shared.ApiException;
import com.personallibrary.shared.BookId;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/books")
class BookController {

    private final UploadService uploads;
    private final BookService books;
    private final PageLabelService pageLabels;

    BookController(UploadService uploads, BookService books, PageLabelService pageLabels) {
        this.uploads = uploads;
        this.books = books;
        this.pageLabels = pageLabels;
    }

    @Operation(summary = "Uploads a PDF", responses = @ApiResponse(responseCode = "201", description = "Created"))
    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<BookDetail> upload(@RequestPart(name = "file", required = false) MultipartFile file,
            @RequestParam(name = "title", required = false) String title,
            @RequestParam(name = "authors", required = false) List<String> authors,
            @RequestParam(name = "tocPages", required = false) String tocPages,
            @RequestParam(name = "tags", required = false) List<String> tags,
            @RequestParam(name = "indexingMode", required = false) String indexingMode) throws IOException {
        if (file == null) {
            throw new UploadRejectedException(Reason.MISSING_FILE, "The request has no file part");
        }
        UploadMetadata metadata = new UploadMetadata(title, authors, tocPages, tags, mode(indexingMode));
        Book book;
        try (InputStream content = file.getInputStream()) {
            book = uploads.upload(file.getOriginalFilename(), file.getContentType(), file.getSize(), content,
                    metadata);
        }
        BookDetail detail = BookDetail.of(books.view(book.bookId()));
        return ResponseEntity.created(URI.create("/api/books/" + detail.id())).body(detail);
    }

    @Operation(summary = "Catalog-ready books, newest first")
    @GetMapping(produces = MediaType.APPLICATION_JSON_VALUE)
    List<BookCardResponse> list() {
        return books.cards().stream().map(BookCardResponse::of).toList();
    }

    @GetMapping(path = "/{id}", produces = MediaType.APPLICATION_JSON_VALUE)
    BookDetail get(@PathVariable UUID id) {
        return BookDetail.of(books.view(new BookId(id)));
    }

    @Operation(summary = "Corrects metadata; the fields that are set get the provenance USER")
    @PatchMapping(path = "/{id}", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    BookDetail patch(@PathVariable UUID id, @RequestBody BookPatch patch) {
        return BookDetail.of(books.update(new BookId(id), patch));
    }

    @Operation(summary = "The cover (page 1 rendered 600 px wide) or its 200 px thumbnail")
    @GetMapping(path = "/{id}/cover", produces = MediaType.IMAGE_PNG_VALUE)
    ResponseEntity<byte[]> cover(@PathVariable UUID id,
            @RequestParam(name = "size", defaultValue = "cover") String size) {
        BookService.CoverSize coverSize = switch (size.toLowerCase(java.util.Locale.ROOT)) {
            case "cover" -> BookService.CoverSize.COVER;
            case "thumbnail" -> BookService.CoverSize.THUMBNAIL;
            default -> throw new ApiException(HttpStatus.BAD_REQUEST, "COVER_SIZE_INVALID",
                    "The cover size must be 'cover' or 'thumbnail'");
        };
        BookService.CoverImage image = books.cover(new BookId(id), coverSize).orElseThrow(
                () -> new ApiException(HttpStatus.NOT_FOUND, "COVER_NOT_FOUND", "This book has no cover image"));
        return ResponseEntity.ok().contentType(MediaType.parseMediaType(image.contentType()))
                .cacheControl(CacheControl.maxAge(java.time.Duration.ofHours(1)).cachePublic())
                .body(image.data());
    }

    @Operation(summary = "Printed page labels declared by the PDF")
    @GetMapping(path = "/{id}/pages", produces = MediaType.APPLICATION_JSON_VALUE)
    PageLabelsResponse pages(@PathVariable UUID id) {
        return PageLabelsResponse.of(pageLabels.get(new BookId(id)));
    }

    /**
     * Streams the original PDF from its large object. Supports a single byte range ({@code Range}), validators
     * ({@code ETag} = SHA-256, {@code If-None-Match}, {@code If-Range}) and {@code download=true} for an attachment.
     */
    @GetMapping("/{id}/file")
    void file(@PathVariable UUID id, @RequestParam(defaultValue = "false") boolean download,
            HttpServletRequest request, HttpServletResponse response) throws IOException {
        BookWithFile entry = books.get(new BookId(id));
        long size = entry.file().sizeBytes();
        String etag = "\"" + entry.file().sha256() + "\"";

        response.setHeader(HttpHeaders.ACCEPT_RANGES, "bytes");
        response.setHeader(HttpHeaders.ETAG, etag);

        if (matches(request.getHeader(HttpHeaders.IF_NONE_MATCH), etag)) {
            response.setStatus(HttpStatus.NOT_MODIFIED.value());
            return;
        }

        long[] range = null;
        String rangeHeader = request.getHeader(HttpHeaders.RANGE);
        String ifRange = request.getHeader(HttpHeaders.IF_RANGE);
        if (rangeHeader != null && (ifRange == null || ifRange.equals(etag))) {
            range = parseRange(rangeHeader, size);
            if (range != null && range.length == 0) {
                response.setHeader(HttpHeaders.CONTENT_RANGE, "bytes */" + size);
                throw new ApiException(HttpStatus.REQUESTED_RANGE_NOT_SATISFIABLE, "RANGE_NOT_SATISFIABLE",
                        "The requested range is outside the file of " + size + " bytes");
            }
        }

        response.setHeader(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition
                .builder(download ? "attachment" : "inline").filename(entry.book().originalFilename(),
                        java.nio.charset.StandardCharsets.UTF_8).build().toString());
        response.setContentType(MediaType.APPLICATION_PDF_VALUE);

        long offset = 0;
        long length = size;
        if (range != null) {
            offset = range[0];
            length = range[1] - range[0] + 1;
            response.setStatus(HttpStatus.PARTIAL_CONTENT.value());
            response.setHeader(HttpHeaders.CONTENT_RANGE, "bytes " + range[0] + "-" + range[1] + "/" + size);
        }
        response.setContentLengthLong(length);
        books.readFile(entry.book(), offset, length, response.getOutputStream());
        response.flushBuffer();
    }

    private static IndexingMode mode(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return IndexingMode.valueOf(value.strip().toUpperCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw UploadMetadata.invalid("The indexing mode must be SYNC or BATCH");
        }
    }

    /** One range of the form bytes=first-last, bytes=first- or bytes=-suffix; digits only. */
    private static final Pattern RANGE = Pattern.compile("(?i)bytes=([0-9]*)-([0-9]*)");

    private static boolean matches(String header, String etag) {
        if (header == null) {
            return false;
        }
        for (String candidate : header.split(",")) {
            String value = candidate.trim();
            if (value.equals("*") || value.equals(etag) || value.equals("W/" + etag)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Parses a single {@code bytes=} range against a file of {@code size} bytes. Returns {@code null} when the header
     * should be ignored (unsupported unit, several ranges, malformed), an empty array when it cannot be satisfied,
     * otherwise {@code {first, last}} (both inclusive).
     */
    static long[] parseRange(String header, long size) {
        Matcher matcher = RANGE.matcher(header.trim());
        if (!matcher.matches()) {
            return null;
        }
        try {
            String from = matcher.group(1);
            String to = matcher.group(2);
            long first;
            long last;
            if (from.isEmpty()) {
                long suffix = Long.parseLong(to);
                if (suffix == 0) {
                    return new long[0];
                }
                first = Math.max(0, size - suffix);
                last = size - 1;
            } else {
                first = Long.parseLong(from);
                if (!to.isEmpty() && Long.parseLong(to) < first) {
                    return null;
                }
                last = to.isEmpty() ? size - 1 : Math.min(Long.parseLong(to), size - 1);
            }
            return first >= size ? new long[0] : new long[] {first, last};
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
