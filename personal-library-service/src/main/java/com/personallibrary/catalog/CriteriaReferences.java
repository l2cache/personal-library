package com.personallibrary.catalog;

import java.util.Collection;
import java.util.Set;
import java.util.UUID;

/**
 * Tells {@link CatalogSearch} which tags and categories still exist. The catalog filters by their ids but does not own
 * them; the module that does implements this, so the catalog depends on no module that depends on it.
 */
public interface CriteriaReferences {

    /** The ids among {@code ids} that are tags. */
    Set<UUID> existingTags(Collection<UUID> ids);

    /** The ids among {@code ids} that are categories. */
    Set<UUID> existingCategories(Collection<UUID> ids);
}
