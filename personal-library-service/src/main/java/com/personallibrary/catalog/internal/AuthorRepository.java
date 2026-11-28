package com.personallibrary.catalog.internal;

import java.util.UUID;

import com.personallibrary.catalog.Author;

import org.springframework.data.repository.ListCrudRepository;

/** Persistence of the {@link Author} aggregate; authors are created through {@code AuthorDirectory}. */
public interface AuthorRepository extends ListCrudRepository<Author, UUID> {
}
