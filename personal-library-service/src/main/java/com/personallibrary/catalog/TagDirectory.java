package com.personallibrary.catalog;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import com.personallibrary.catalog.internal.TagRepository;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** Finds or creates tags by normalised (case-insensitive) name. Safe under concurrent uploads. */
@Component
class TagDirectory {

    private final JdbcClient jdbc;
    private final TagRepository tags;

    TagDirectory(JdbcClient jdbc, TagRepository tags) {
        this.jdbc = jdbc;
        this.tags = tags;
    }

    /** The tag ids for {@code names} (no repeats); unknown names create tags with the given origin. */
    Set<UUID> resolve(List<String> names, TagSource origin) {
        Set<UUID> ids = new LinkedHashSet<>();
        for (String name : names) {
            Tag candidate = Tag.create(name, origin);
            ids.add(jdbc.sql("""
                    INSERT INTO tag (id, name, normalized_name, origin)
                    VALUES (:id, :name, :normalized, :origin)
                    ON CONFLICT (normalized_name) DO UPDATE SET normalized_name = EXCLUDED.normalized_name
                    RETURNING id""")
                    .param("id", candidate.id()).param("name", candidate.name())
                    .param("normalized", candidate.normalizedName()).param("origin", origin.name())
                    .query(UUID.class).single());
        }
        return ids;
    }

    List<Tag> find(Iterable<UUID> ids) {
        return tags.findAllById(ids);
    }
}
