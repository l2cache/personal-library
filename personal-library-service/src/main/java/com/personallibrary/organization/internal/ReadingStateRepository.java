package com.personallibrary.organization.internal;

import java.util.UUID;

import com.personallibrary.organization.ReadingState;

import org.springframework.data.repository.ListCrudRepository;

/** Persistence of the {@link ReadingState} aggregate, keyed by book id. */
public interface ReadingStateRepository extends ListCrudRepository<ReadingState, UUID> {
}
