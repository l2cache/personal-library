package com.personallibrary.organization.internal;

import java.util.UUID;

import com.personallibrary.organization.Tag;

import org.springframework.data.repository.ListCrudRepository;

/** Persistence of the {@link Tag} aggregate; tags are created through {@code TagDirectory} or {@code TagService}. */
public interface TagRepository extends ListCrudRepository<Tag, UUID> {

    java.util.Optional<Tag> findByNormalizedName(String normalizedName);
}
