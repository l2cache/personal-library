package com.personallibrary.organization.internal;

import java.util.UUID;

import com.personallibrary.organization.Category;

import org.springframework.data.repository.ListCrudRepository;

/** Persistence of the {@link Category} aggregate. */
public interface CategoryRepository extends ListCrudRepository<Category, UUID> {
}
