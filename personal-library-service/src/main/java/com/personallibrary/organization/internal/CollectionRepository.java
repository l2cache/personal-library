package com.personallibrary.organization.internal;

import java.util.Optional;
import java.util.UUID;

import com.personallibrary.organization.BookCollection;

import org.springframework.data.repository.ListCrudRepository;

/** Persistence of the {@link BookCollection} aggregate; the books of a manual collection are not part of it. */
public interface CollectionRepository extends ListCrudRepository<BookCollection, UUID> {

    Optional<BookCollection> findByNormalizedName(String normalizedName);
}
