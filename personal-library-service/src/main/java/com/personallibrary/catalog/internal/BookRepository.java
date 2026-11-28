package com.personallibrary.catalog.internal;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.personallibrary.catalog.Book;

import org.springframework.data.repository.ListCrudRepository;

/** Persistence of the {@link Book} aggregate. */
public interface BookRepository extends ListCrudRepository<Book, UUID> {

    Optional<Book> findByPdfBlobId(UUID pdfBlobId);

    List<Book> findAllByOrderByCreatedAtDescIdDesc();

    /** Stored books whose identification was never applied. */
    List<Book> findAllByCatalogReadyAtIsNullOrderByCreatedAtAsc();
}
