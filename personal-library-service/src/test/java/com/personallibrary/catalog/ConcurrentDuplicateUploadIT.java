package com.personallibrary.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import com.personallibrary.AbstractIntegrationTest;
import com.personallibrary.TestPdfFactory;
import com.personallibrary.catalog.internal.BookRepository;
import com.personallibrary.storage.BlobInfo;
import com.personallibrary.storage.CacheDirectory;
import com.personallibrary.storage.DuplicateBlobException;
import com.personallibrary.storage.PdfBlobStore;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;

/** A lost race between two identical uploads is reported like any other duplicate, with the existing book. */
class ConcurrentDuplicateUploadIT extends AbstractIntegrationTest {

    @Autowired
    UploadService uploads;
    @Autowired
    EligibilityPolicy policy;
    @Autowired
    CacheDirectory cache;
    @Autowired
    BookRepository books;
    @Autowired
    PdfBlobStore realStore;
    @Autowired
    PlatformTransactionManager transactionManager;
    @Autowired
    PdfExtractor extractor;
    @Autowired
    IdentificationService identification;
    @Autowired
    AuthorDirectory authors;
    @Autowired
    TagDirectory tags;
    @Autowired
    org.springframework.jdbc.core.simple.JdbcClient jdbc;
    @Autowired
    org.springframework.context.ApplicationEventPublisher events;

    @Test
    void identicalUploadsAtTheSameTimeYieldOneBookAndDuplicatesWithTheExistingId() throws Exception {
        byte[] pdf = TestPdfFactory.pdf(2, "concurrent-duplicates");
        int threads = 6;
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<Object>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                Callable<Object> task = () -> {
                    start.await();
                    try {
                        return uploads.upload("same.pdf", "application/pdf", pdf.length,
                                new ByteArrayInputStream(pdf));
                    } catch (UploadRejectedException e) {
                        return e;
                    }
                };
                futures.add(pool.submit(task));
            }
            start.countDown();
            List<Book> created = new ArrayList<>();
            List<UploadRejectedException> rejected = new ArrayList<>();
            for (Future<Object> future : futures) {
                Object result = future.get();
                if (result instanceof Book book) {
                    created.add(book);
                } else {
                    rejected.add((UploadRejectedException) result);
                }
            }
            assertThat(created).hasSize(1);
            assertThat(rejected).hasSize(threads - 1).allSatisfy(e -> {
                assertThat(e.reason()).isEqualTo(UploadRejectedException.Reason.DUPLICATE);
                assertThat(e.properties()).containsEntry("existingBookId", created.get(0).id().toString());
            });
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void duplicateKeyRaceReportsTheExistingBook() throws Exception {
        byte[] pdf = TestPdfFactory.pdf(2, "simulated-race");
        Book first = uploads.upload("first.pdf", "application/pdf", pdf.length, new ByteArrayInputStream(pdf));
        String sha = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(pdf));

        // A store that behaves as if a concurrent upload committed the same content between check and insert.
        PdfBlobStore racing = new PdfBlobStore(null, null, transactionManager) {
            @Override
            public BlobInfo store(InputStream in, long maxBytes) throws IOException {
                throw new DuplicateBlobException(sha, null);
            }

            @Override
            public Optional<BlobInfo> findBySha256(String s) {
                return realStore.findBySha256(s);
            }
        };
        UploadService service = new UploadService(policy, racing, cache, books, extractor, identification, authors, tags, jdbc, events,
                transactionManager);

        assertThatThrownBy(() -> service.upload("second.pdf", "application/pdf", pdf.length,
                new ByteArrayInputStream(pdf)))
                .isInstanceOfSatisfying(UploadRejectedException.class, e -> {
                    assertThat(e.reason()).isEqualTo(UploadRejectedException.Reason.DUPLICATE);
                    assertThat(e.properties()).containsEntry("existingBookId", first.id().toString());
                });
    }
}
