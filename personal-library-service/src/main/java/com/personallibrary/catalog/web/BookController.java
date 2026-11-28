package com.personallibrary.catalog.web;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.util.List;
import java.util.UUID;

import com.personallibrary.catalog.Book;
import com.personallibrary.catalog.BookService;
import com.personallibrary.catalog.BookService.BookWithFile;
import com.personallibrary.catalog.UploadService;
import com.personallibrary.shared.ApiException;
import com.personallibrary.shared.BookId;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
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

    BookController(UploadService uploads, BookService books) {
        this.uploads = uploads;
        this.books = books;
    }

    @Operation(summary = "Uploads a PDF", responses = @ApiResponse(responseCode = "201", description = "Created"))
    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<BookDetail> upload(@RequestPart("file") MultipartFile file) throws IOException {
        Book book;
        try (InputStream content = file.getInputStream()) {
            book = uploads.upload(file.getOriginalFilename(), file.getContentType(), file.getSize(), content);
        }
        BookDetail detail = BookDetail.of(books.get(book.id()));
        return ResponseEntity.created(URI.create("/api/books/" + detail.id())).body(detail);
    }

    @GetMapping(produces = MediaType.APPLICATION_JSON_VALUE)
    List<BookDetail> list() {
        return books.list().stream().map(BookDetail::of).toList();
    }

    @GetMapping(path = "/{id}", produces = MediaType.APPLICATION_JSON_VALUE)
    BookDetail get(@PathVariable UUID id) {
        return BookDetail.of(books.get(new BookId(id)));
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
        String spec = header.trim();
        if (!spec.regionMatches(true, 0, "bytes=", 0, 6) || spec.contains(",")) {
            return null;
        }
        spec = spec.substring(6).trim();
        int dash = spec.indexOf('-');
        if (dash < 0) {
            return null;
        }
        try {
            String from = spec.substring(0, dash).trim();
            String to = spec.substring(dash + 1).trim();
            long first;
            long last;
            if (from.isEmpty()) {
                long suffix = Long.parseLong(to);
                if (suffix <= 0) {
                    return new long[0];
                }
                first = Math.max(0, size - suffix);
                last = size - 1;
            } else {
                first = Long.parseLong(from);
                last = to.isEmpty() ? size - 1 : Math.min(Long.parseLong(to), size - 1);
                if (to.length() > 0 && Long.parseLong(to) < first) {
                    return null;
                }
            }
            if (first >= size) {
                return new long[0];
            }
            return new long[] {first, last};
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
