package com.personallibrary.catalog.internal;

import java.util.UUID;

import com.personallibrary.catalog.Tag;

import org.springframework.data.repository.ListCrudRepository;

/** Persistence of the {@link Tag} aggregate; tags are created through {@code TagDirectory}. */
public interface TagRepository extends ListCrudRepository<Tag, UUID> {
}
