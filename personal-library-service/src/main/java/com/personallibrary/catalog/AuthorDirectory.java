package com.personallibrary.catalog;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.UUID;

import com.personallibrary.catalog.internal.AuthorRepository;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Finds or creates authors by normalised name. Safe under concurrent uploads: one atomic upsert per author, issued in
 * the order of the normalised names, so two uploads that share authors take the row locks in the same order and cannot
 * deadlock.
 */
@Component
class AuthorDirectory {

    private final JdbcClient jdbc;
    private final AuthorRepository authors;

    AuthorDirectory(JdbcClient jdbc, AuthorRepository authors) {
        this.jdbc = jdbc;
        this.authors = authors;
    }

    /** The author ids for {@code names}, in the order of the names and without repeats. */
    List<UUID> resolve(List<String> names) {
        Map<String, Author> byKey = new TreeMap<>();
        List<String> order = new ArrayList<>();
        for (String name : names) {
            Author candidate = Author.create(name);
            if (byKey.putIfAbsent(candidate.normalizedName(), candidate) == null) {
                order.add(candidate.normalizedName());
            }
        }
        Map<String, UUID> ids = new HashMap<>();
        for (Author candidate : byKey.values()) { // sorted by normalised name
            ids.put(candidate.normalizedName(), jdbc.sql("""
                    INSERT INTO author (id, display_name, sort_name, normalized_name)
                    VALUES (:id, :name, :sortName, :normalized)
                    ON CONFLICT (normalized_name) DO UPDATE SET normalized_name = EXCLUDED.normalized_name
                    RETURNING id""")
                    .param("id", candidate.id()).param("name", candidate.displayName())
                    .param("sortName", candidate.sortName()).param("normalized", candidate.normalizedName())
                    .query(UUID.class).single());
        }
        return order.stream().map(ids::get).toList();
    }

    List<Author> find(List<UUID> ids) {
        Map<UUID, Author> byId = new HashMap<>();
        authors.findAllById(ids).forEach(a -> byId.put(a.id(), a));
        return ids.stream().map(byId::get).filter(Objects::nonNull).toList();
    }
}
