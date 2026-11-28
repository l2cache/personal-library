package com.personallibrary.organization;

import java.util.List;
import java.util.UUID;

import com.personallibrary.organization.internal.TagRepository;
import com.personallibrary.shared.ApiException;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** The tag vocabulary: list with usage, create, rename, describe, delete. Attaching tags to books is {@link BookTagging}. */
@Service
public class TagService {

    public static final int DESCRIPTION_MAX = 500;
    public static final int MAX_LIST = 500;

    /** A tag with the number of catalog-ready books that show it. */
    public record TagView(UUID id, String name, String description, TagSource origin, long bookCount) {
    }

    private final TagRepository tags;
    private final JdbcClient jdbc;
    private final CardFacetProjector facets;

    TagService(TagRepository tags, JdbcClient jdbc, CardFacetProjector facets) {
        this.tags = tags;
        this.jdbc = jdbc;
        this.facets = facets;
    }

    /**
     * Tags by name; with {@code text}, only those whose name contains it or resembles it (typos tolerated).
     *
     * @param limit at most {@value #MAX_LIST}
     */
    public List<TagView> list(String text, int limit) {
        if (limit < 1 || limit > MAX_LIST) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "LIMIT_INVALID",
                    "The limit must be between 1 and " + MAX_LIST);
        }
        String query = text == null || text.isBlank() ? null : Tag.normalize(text);
        return jdbc.sql("SELECT t.id, t.name, t.description, t.origin, (SELECT count(*) FROM book_card c"
                + " WHERE c.tag_ids @> ARRAY[t.id]) AS books FROM tag t"
                + (query == null ? "" : " WHERE position(:q IN t.normalized_name) > 0 OR t.normalized_name % :q")
                + " ORDER BY t.normalized_name LIMIT :limit")
                .params(query == null ? java.util.Map.of("limit", limit) : java.util.Map.of("limit", limit, "q", query))
                .query((rs, row) -> new TagView(rs.getObject("id", UUID.class), rs.getString("name"),
                        rs.getString("description"), TagSource.valueOf(rs.getString("origin")), rs.getLong("books")))
                .list();
    }

    /** @throws ApiException {@code TAG_NOT_FOUND} (404) */
    public TagView get(UUID id) {
        return view(find(id));
    }

    /** @throws ApiException {@code TAG_EXISTS} (409), {@code TAG_INVALID} (400) */
    @Transactional
    public TagView create(String name, String description) {
        Tag tag = Tag.create(checkedName(name), TagSource.USER).withDescription(checkedDescription(description));
        try {
            tag = tags.save(tag);
        } catch (DuplicateKeyException e) {
            throw exists(tag.name());
        }
        return view(tag);
    }

    /**
     * @param name        null leaves the name
     * @param description null leaves it, an empty text clears it
     * @throws ApiException {@code TAG_NOT_FOUND} (404), {@code TAG_EXISTS} (409), {@code TAG_INVALID} (400)
     */
    @Transactional
    public TagView update(UUID id, String name, String description) {
        Tag tag = find(id);
        if (name != null) {
            tag = tag.renamed(checkedName(name));
        }
        if (description != null) {
            tag = tag.withDescription(checkedDescription(description));
        }
        try {
            tag = tags.save(tag);
        } catch (DuplicateKeyException e) {
            throw exists(tag.name());
        } catch (OptimisticLockingFailureException e) {
            throw new ApiException(HttpStatus.CONFLICT, "TAG_CONFLICT", "The tag was changed meanwhile; try again");
        }
        return view(tag);
    }

    /** Deletes the tag and removes it from every book. @throws ApiException {@code TAG_NOT_FOUND} (404) */
    @Transactional
    public void delete(UUID id) {
        Tag tag = find(id);
        List<UUID> bookIds = jdbc.sql("SELECT DISTINCT book_id FROM book_tag WHERE tag_id = :id").param("id", id)
                .query(UUID.class).list();
        jdbc.sql("DELETE FROM book_tag WHERE tag_id = :id").param("id", id).update();
        tags.delete(tag);
        facets.refresh(bookIds);
    }

    private Tag find(UUID id) {
        return tags.findById(id).orElseThrow(
                () -> new ApiException(HttpStatus.NOT_FOUND, "TAG_NOT_FOUND", "No tag with id " + id));
    }

    private TagView view(Tag tag) {
        long books = jdbc.sql("SELECT count(*) FROM book_card WHERE tag_ids @> ARRAY[CAST(:id AS uuid)]")
                .param("id", tag.id()).query(Long.class).single();
        return new TagView(tag.id(), tag.name(), tag.description(), tag.origin(), books);
    }

    private static String checkedName(String name) {
        if (name == null || name.isBlank()) {
            throw BookTagging.invalid("A tag needs a name");
        }
        String display = Tag.displayName(name);
        if (display.length() > BookTagging.TAG_MAX) {
            throw BookTagging.invalid("A tag has at most " + BookTagging.TAG_MAX + " characters");
        }
        return display;
    }

    private static String checkedDescription(String description) {
        if (description == null || description.isBlank()) {
            return null;
        }
        if (description.length() > DESCRIPTION_MAX) {
            throw BookTagging.invalid("A description has at most " + DESCRIPTION_MAX + " characters");
        }
        return description.strip();
    }

    private static ApiException exists(String name) {
        return new ApiException(HttpStatus.CONFLICT, "TAG_EXISTS", "A tag named '" + name + "' exists already");
    }
}
