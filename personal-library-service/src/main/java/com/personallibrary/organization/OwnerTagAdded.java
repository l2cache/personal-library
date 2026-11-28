package com.personallibrary.organization;

import com.personallibrary.shared.BookId;

/** Published in the transaction in which the owner adds a tag to a book. */
public record OwnerTagAdded(BookId bookId) {
}
