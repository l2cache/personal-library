package com.personallibrary.organization;

import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

import com.personallibrary.organization.internal.TagRepository;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** Finds or creates tags by normalised (case-insensitive) name; upserts in name order like {@link AuthorDirectory}. */
@Component
class TagDirectory {

    private final JdbcClient jdbc;
    private final TagRepository tags;

    TagDirectory(JdbcClient jdbc, TagRepository tags) {
        this.jdbc = jdbc;
        this.tags = tags;
    }

    /** The tag ids for {@code names} (no repeats, in the order of the names); unknown names create tags. */
    Set<UUID> resolve(List<String> names, TagSource origin) {
        Map<String, Tag> byKey = new TreeMap<>();
        List<String> order = new java.util.ArrayList<>();
        for (String name : names) {
            Tag candidate = Tag.create(name, origin);
            if (byKey.putIfAbsent(candidate.normalizedName(), candidate) == null) {
                order.add(candidate.normalizedName());
            }
        }
        Map<String, UUID> ids = new HashMap<>();
        for (Tag candidate : byKey.values()) {
            ids.put(candidate.normalizedName(), jdbc.sql("""
                    INSERT INTO tag (id, name, normalized_name, origin)
                    VALUES (:id, :name, :normalized, :origin)
                    ON CONFLICT (normalized_name) DO UPDATE SET normalized_name = EXCLUDED.normalized_name
                    RETURNING id""")
                    .param("id", candidate.id()).param("name", candidate.name())
                    .param("normalized", candidate.normalizedName()).param("origin", origin.name())
                    .query(UUID.class).single());
        }
        Set<UUID> result = new LinkedHashSet<>();
        order.forEach(key -> result.add(ids.get(key)));
        return result;
    }

    List<Tag> find(Iterable<UUID> ids) {
        return tags.findAllById(ids);
    }
}
