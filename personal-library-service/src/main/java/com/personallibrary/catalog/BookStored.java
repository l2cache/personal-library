package com.personallibrary.catalog;

import java.util.List;

import com.personallibrary.shared.BookId;

/**
 * Published synchronously, in the transaction that stores a new book, before the book can be catalog-ready.
 * {@code userTags} are the tag names the owner supplied with the upload; the organization module attaches them.
 */
public record BookStored(BookId bookId, List<String> userTags) {
}
