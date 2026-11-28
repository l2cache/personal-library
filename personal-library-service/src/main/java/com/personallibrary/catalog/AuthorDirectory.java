package com.personallibrary.catalog;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import com.personallibrary.catalog.internal.AuthorRepository;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** Finds or creates authors by normalised name. Safe under concurrent uploads (one atomic upsert). */
@Component
class AuthorDirectory {

    private final JdbcClient jdbc;
    private final AuthorRepository authors;

    AuthorDirectory(JdbcClient jdbc, AuthorRepository authors) {
        this.jdbc = jdbc;
        this.authors = authors;
    }

    /** The author ids for {@code names}, in order and without repeats; unknown names create authors. */
    List<UUID> resolve(List<String> names) {
        List<UUID> ids = new ArrayList<>();
        for (String name : names) {
            Author candidate = Author.create(name);
            UUID id = jdbc.sql("""
                    INSERT INTO author (id, name, normalized_name, sort_key)
                    VALUES (:id, :name, :normalized, :sortKey)
                    ON CONFLICT (normalized_name) DO UPDATE SET normalized_name = EXCLUDED.normalized_name
                    RETURNING id""")
                    .param("id", candidate.id()).param("name", candidate.name())
                    .param("normalized", candidate.normalizedName()).param("sortKey", candidate.sortKey())
                    .query(UUID.class).single();
            if (!ids.contains(id)) {
                ids.add(id);
            }
        }
        return ids;
    }

    List<Author> find(List<UUID> ids) {
        var byId = new java.util.HashMap<UUID, Author>();
        authors.findAllById(ids).forEach(a -> byId.put(a.id(), a));
        return ids.stream().map(byId::get).filter(java.util.Objects::nonNull).toList();
    }
}
