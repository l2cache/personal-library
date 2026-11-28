package com.personallibrary.organization;

import java.util.Collection;
import java.util.Set;
import java.util.UUID;

import com.personallibrary.catalog.CriteriaReferences;
import com.personallibrary.catalog.SqlArrays;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** Answers the catalog's question which tags and categories of a search still exist. */
@Component
class OrganizationCriteriaReferences implements CriteriaReferences {

    private final JdbcClient jdbc;

    OrganizationCriteriaReferences(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Set<UUID> existingTags(Collection<UUID> ids) {
        return existing("tag", ids);
    }

    @Override
    public Set<UUID> existingCategories(Collection<UUID> ids) {
        return existing("category", ids);
    }

    private Set<UUID> existing(String table, Collection<UUID> ids) {
        if (ids.isEmpty()) {
            return Set.of();
        }
        return Set.copyOf(jdbc.sql("SELECT id FROM " + table + " WHERE id = ANY (CAST(:ids AS uuid[]))")
                .param("ids", SqlArrays.uuids(ids)).query(UUID.class).list());
    }
}
