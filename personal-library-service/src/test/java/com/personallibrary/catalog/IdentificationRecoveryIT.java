package com.personallibrary.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import java.io.ByteArrayInputStream;
import java.util.Optional;
import java.util.UUID;

import com.personallibrary.AbstractIntegrationTest;
import com.personallibrary.TestPdfFactory;
import com.personallibrary.catalog.internal.BookRepository;
import com.personallibrary.storage.CacheDirectory;
import com.personallibrary.storage.PdfBlobStore;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * A book left pending by a crash between the upload transaction and the transaction that applies the identification
 * is completed by the recovery, through the same path as an upload.
 */
class IdentificationRecoveryIT extends AbstractIntegrationTest {

    @Autowired
    EligibilityPolicy policy;
    @Autowired
    CacheDirectory cache;
    @Autowired
    BookRepository books;
    @Autowired
    PdfBlobStore blobStore;
    @Autowired
    PlatformTransactionManager transactionManager;
    @Autowired
    PdfExtractor extractor;
    @Autowired
    AuthorDirectory authors;
    @Autowired
    TagDirectory tags;
    @Autowired
    JdbcClient jdbc;
    @Autowired
    ApplicationEventPublisher events;
    @Autowired
    IdentificationRecovery recovery;
    @Autowired
    BookService bookService;

    /** Stores a book the way the first transaction does and then "crashes": identification never runs. */
    private UUID uploadThatCrashes(String filename, byte[] pdf) throws Exception {
        IdentificationService crashing = mock(IdentificationService.class);
        UploadService service = new UploadService(policy, blobStore, cache, books, extractor, crashing, authors,
                tags, jdbc, events, transactionManager);
        return service.upload(filename, "application/pdf", pdf.length, new ByteArrayInputStream(pdf)).id();
    }

    @Test
    void aPendingBookIsNotListedAndShowsItsStateUntilRecoveryCompletesIt() throws Exception {
        UUID id = uploadThatCrashes("Crashed Upload.pdf", TestPdfFactory.pdf(2, "crash-" + System.nanoTime()));

        assertThat(jdbc.sql("SELECT identification_state FROM book WHERE id = :id").param("id", id)
                .query(String.class).single()).isEqualTo("PENDING");
        assertThat(jdbc.sql("SELECT catalog_ready_at IS NULL FROM book WHERE id = :id").param("id", id)
                .query(Boolean.class).single()).isTrue();
        assertThat(jdbc.sql("SELECT count(*) FROM book_card WHERE book_id = :id").param("id", id)
                .query(Integer.class).single()).isZero();
        assertThat(bookService.cards(null, 200).items()).noneMatch(c -> c.id().equals(id));

        recovery.recoverNow();

        assertThat(jdbc.sql("SELECT identification_state FROM book WHERE id = :id").param("id", id)
                .query(String.class).single()).isEqualTo("IDENTIFIED");
        assertThat(jdbc.sql("SELECT title FROM book_card WHERE book_id = :id").param("id", id).query(String.class)
                .single()).isEqualTo("Crashed Upload");
        assertThat(jdbc.sql("SELECT count(*) FROM llm_call WHERE book_id = :id").param("id", id)
                .query(Integer.class).single()).isEqualTo(1);
        // Recovery does not run twice for the same book.
        assertThat(recovery.recoverNow()).isGreaterThanOrEqualTo(0);
        assertThat(jdbc.sql("SELECT count(*) FROM llm_call WHERE book_id = :id").param("id", id)
                .query(Integer.class).single()).isEqualTo(1);
        assertThat(jdbc.sql("SELECT count(*) FROM event_publication WHERE event_type LIKE '%BookCatalogued'"
                + " AND listener_id LIKE '%BookCataloguedLogger%' AND serialized_event LIKE :id")
                .param("id", "%" + id + "%").query(Integer.class).single())
                .isEqualTo(1);
    }

    @Test
    void recoveryKeepsTheOwnersValues() throws Exception {
        // A crashed upload with a supplied title: recovery keeps it (USER) and completes the rest.
        byte[] pdf = TestPdfFactory.pdf(2, "crash-owner-" + System.nanoTime());
        IdentificationService crashing = mock(IdentificationService.class);
        UploadService service = new UploadService(policy, blobStore, cache, books, extractor, crashing, authors,
                tags, jdbc, events, transactionManager);
        UUID id = service.upload("Owner.pdf", "application/pdf", pdf.length, new ByteArrayInputStream(pdf),
                new UploadMetadata("Owner Title", java.util.List.of(), null, java.util.List.of(), null)).id();

        recovery.recoverNow();

        Book book = books.findById(id).orElseThrow();
        assertThat(book.identificationStatus().state()).isEqualTo(IdentificationState.IDENTIFIED);
        assertThat(book.identification().title()).isEqualTo("Owner Title");
        assertThat(book.identification().titleSource()).isEqualTo(FieldSource.USER);
        assertThat(book.authorsSource()).isEqualTo(FieldSource.MODEL);
        assertThat(Optional.ofNullable(book.catalogReadyAt())).isPresent();
    }
}
