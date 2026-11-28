package com.personallibrary.organization;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.personallibrary.catalog.BookService;
import com.personallibrary.catalog.ReadingStatus;
import com.personallibrary.organization.internal.ReadingStateRepository;
import com.personallibrary.shared.ApiException;
import com.personallibrary.shared.BookId;

/** Favourite flag and reading status of books. */
@Service
public class ReadingStateService {

    private final ReadingStateRepository states;
    private final BookService books;
    private final CardFacetProjector facets;
    private final OrganizationLock lock;

    ReadingStateService(ReadingStateRepository states, BookService books, CardFacetProjector facets,
            OrganizationLock lock) {
        this.states = states;
        this.books = books;
        this.facets = facets;
        this.lock = lock;
    }

    /** @throws ApiException {@code BOOK_NOT_FOUND} (404) */
    public ReadingState get(BookId bookId) {
        books.requireExists(bookId);
        return states.findById(bookId.value()).orElseGet(() -> ReadingState.initial(bookId.value()));
    }

    /**
     * Changes the given parts; null leaves a part as it is.
     *
     * @throws ApiException {@code BOOK_NOT_FOUND} (404), {@code READING_STATE_CONFLICT} (409) when changed
     *                      concurrently
     */
    @Transactional
    public ReadingState update(BookId bookId, Boolean favorite, ReadingStatus status) {
        books.requireExists(bookId);
        lock.lock(bookId.value());
        ReadingState next = get(bookId).with(favorite, status);
        try {
            next = states.save(next);
        } catch (DuplicateKeyException | OptimisticLockingFailureException e) {
            throw new ApiException(HttpStatus.CONFLICT, "READING_STATE_CONFLICT",
                    "The reading state was changed meanwhile; try again");
        }
        facets.refresh(bookId.value());
        return next;
    }
}
