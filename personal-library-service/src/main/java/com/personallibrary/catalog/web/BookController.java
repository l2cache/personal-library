package com.personallibrary.catalog.web;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.personallibrary.catalog.Book;
import com.personallibrary.catalog.BookPatch;
import com.personallibrary.catalog.BookService;
import com.personallibrary.catalog.BookService.BookWithFile;
import com.personallibrary.catalog.CatalogCriteria;
import com.personallibrary.catalog.CatalogSearch;
import com.personallibrary.catalog.CatalogSort;
import com.personallibrary.catalog.IndexingStatus;
import com.personallibrary.catalog.ReadingStatus;
import com.personallibrary.catalog.IdentificationOutcome;
import com.personallibrary.catalog.IdentificationService;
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
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/books")
class BookController {

    private static final CacheControl IMMUTABLE = CacheControl.maxAge(java.time.Duration.ofDays(365)).cachePublic()
            .immutable();

    private final UploadService uploads;
    private final BookService books;
    private final CatalogSearch search;
    private final PageLabelService pageLabels;
    private final IdentificationService identification;

    BookController(UploadService uploads, BookService books, CatalogSearch search, PageLabelService pageLabels,
            IdentificationService identification) {
        this.uploads = uploads;
        this.books = books;
        this.search = search;
        this.pageLabels = pageLabels;
        this.identification = identification;
    }

    @Operation(summary = "Uploads a PDF; the optional JSON part 'metadata' carries what the owner knows",
            description = "Returns when the book is catalog-ready. When the model could not identify it, the book is"
                    + " still created and its identificationState is FALLBACK.",
            responses = @ApiResponse(responseCode = "201", description = "Created"))
    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<BookDetail> upload(@RequestPart(name = "file", required = false) MultipartFile file,
            @RequestPart(name = "metadata", required = false) UploadMetadata metadataPart) throws IOException {
        if (file == null) {
            throw new UploadRejectedException(Reason.MISSING_FILE, "The request has no file part");
        }
        UploadMetadata metadata = metadataPart == null ? UploadMetadata.NONE : metadataPart;
        Book book;
        try (InputStream content = file.getInputStream()) {
            book = uploads.upload(file.getOriginalFilename(), file.getContentType(), file.getSize(), content,
                    metadata);
        }
        BookDetail detail = BookDetail.of(books.view(book.bookId()));
        return ResponseEntity.created(URI.create("/api/books/" + detail.id())).eTag(etag(detail))
                .body(detail);
    }

    @Operation(summary = "Catalog-ready books that match the criteria, one page at a time",
            description = "Every parameter narrows the result. q searches title, subtitle and authors (word"
                    + " beginnings, typo-tolerant); author, category, readingStatus, language and indexingStatus"
                    + " match any of the values given, tag requires all. sort defaults to RELEVANCE with q and"
                    + " ADDED (newest first) without.")
    @GetMapping(produces = MediaType.APPLICATION_JSON_VALUE)
    BookCardPageResponse list(@RequestParam(name = "cursor", required = false) String cursor,
            @RequestParam(name = "limit", defaultValue = "" + CatalogSearch.DEFAULT_PAGE_SIZE) int limit,
            @RequestParam(name = "sort", required = false) CatalogSort sort,
            @RequestParam(name = "q", required = false) String text,
            @RequestParam(name = "author", required = false) List<UUID> authors,
            @RequestParam(name = "tag", required = false) List<UUID> tags,
            @RequestParam(name = "category", required = false) List<UUID> categories,
            @RequestParam(name = "readingStatus", required = false) List<ReadingStatus> readingStatuses,
            @RequestParam(name = "favorite", required = false) Boolean favorite,
            @RequestParam(name = "language", required = false) List<String> languages,
            @RequestParam(name = "yearFrom", required = false) Integer yearFrom,
            @RequestParam(name = "yearTo", required = false) Integer yearTo,
            @RequestParam(name = "indexingStatus", required = false) List<IndexingStatus> indexingStatuses) {
        CatalogCriteria criteria = new CatalogCriteria(text, set(authors), set(tags), set(categories),
                set(readingStatuses), favorite, set(languages), yearFrom, yearTo, set(indexingStatuses));
        return BookCardPageResponse.of(search.search(criteria, sort, cursor, limit));
    }

    private static <T> java.util.Set<T> set(List<T> values) {
        return values == null ? null : new java.util.HashSet<>(values);
    }

    @GetMapping(path = "/{id}", produces = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<BookDetail> get(@PathVariable UUID id) {
        BookDetail detail = BookDetail.of(books.view(new BookId(id)));
        // Processing changes the indexing status and the cover without bumping the version, so the ETag is a validator
        // of the whole representation; clients revalidate every time and get a 304 only while nothing changed.
        return ResponseEntity.ok().cacheControl(CacheControl.noCache()).eTag(etag(detail)).body(detail);
    }

    @Operation(summary = "Identifies the book again, in any state",
            description = "Never overwrites fields with USER provenance; a worse or empty model answer does not erase an"
                    + " earlier good one. The answer says what happened (outcome IDENTIFIED, KEPT or FALLBACK)."
                    + " 409 BOOK_IDENTIFICATION_IN_PROGRESS while another identification of the book runs.")
    @PostMapping(path = "/{id}/identification", produces = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<IdentificationResultResponse> identify(@PathVariable UUID id) {
        IdentificationOutcome outcome = identification.reidentify(new BookId(id));
        BookDetail detail = BookDetail.of(books.view(outcome.book()));
        return ResponseEntity.ok().eTag(etag(detail)).body(new IdentificationResultResponse(detail,
                outcome.result(), outcome.message(), outcome.callId()));
    }

    @Operation(summary = "Corrects metadata; the fields that are set get the provenance USER",
            description = "Send the version of the book you loaded as If-Match (an ETag as returned by GET); 412 when"
                    + " the book changed since.")
    @PatchMapping(path = "/{id}", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<BookDetail> patch(@PathVariable UUID id, @RequestBody BookPatch patch,
            @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch) {
        BookDetail detail = BookDetail.of(books.update(new BookId(id), patch, version(ifMatch)));
        return ResponseEntity.ok().eTag(etag(detail)).body(detail);
    }

    @Operation(summary = "The cover (page 1 fitted into 600 x 1200 px) or its thumbnail (200 x 400 px)",
            description = "Immutable: the ETag identifies the bytes, the response is cached for a year.")
    @GetMapping(path = "/{id}/cover", produces = MediaType.IMAGE_PNG_VALUE)
    ResponseEntity<byte[]> cover(@PathVariable UUID id,
            @RequestParam(name = "size", defaultValue = "full") String size,
            @RequestHeader(name = HttpHeaders.IF_NONE_MATCH, required = false) String ifNoneMatch) {
        BookService.CoverSize coverSize = switch (size) {
            case "full" -> BookService.CoverSize.FULL;
            case "thumb" -> BookService.CoverSize.THUMB;
            default -> throw new ApiException(HttpStatus.BAD_REQUEST, "COVER_SIZE_INVALID",
                    "The cover size must be 'thumb' or 'full'");
        };
        BookService.CoverImage image = books.cover(new BookId(id), coverSize).orElseThrow(
                () -> new ApiException(HttpStatus.NOT_FOUND, "COVER_NOT_FOUND", "This book has no cover image"));
        String etag = "\"" + image.id() + "\"";
        if (matches(ifNoneMatch, etag)) {
            return ResponseEntity.status(HttpStatus.NOT_MODIFIED).eTag(etag).cacheControl(IMMUTABLE).build();
        }
        return ResponseEntity.ok().contentType(MediaType.parseMediaType(image.contentType())).eTag(etag)
                .cacheControl(IMMUTABLE).body(image.data());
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

    /**
     * The ETag of a book: {@code "<version>-<digest>"}. The version is the optimistic-locking token that
     * {@code PATCH} reads from {@code If-Match}; the digest (12 hex characters of SHA-256 over the whole representation)
     * changes with anything in the response, such as the indexing status or the cover, which processing changes without
     * a new version. So the ETag validates the representation, and only its version prefix is a concurrency check.
     */
    static String etag(BookDetail detail) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(detail.toString().getBytes(StandardCharsets.UTF_8));
            return "\"" + detail.version() + "-" + HexFormat.of().formatHex(hash, 0, 6) + "\"";
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * The version in an {@code If-Match} header: the ETag of a book ({@code "3-9f2c4a1b7d30"}, only the part before the
     * dash counts) or a bare version ({@code "3"}); null when absent.
     */
    private static Long version(String ifMatch) {
        if (ifMatch == null || ifMatch.isBlank() || ifMatch.strip().equals("*")) {
            return null;
        }
        try {
            return Long.parseLong(ifMatch.strip().replaceFirst("^W/", "").replace("\"", "").replaceFirst("-.*$", ""));
        } catch (NumberFormatException e) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "IF_MATCH_INVALID",
                    "If-Match must be the ETag of the book as returned by GET");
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
