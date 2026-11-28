package com.personallibrary.organization;

import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.personallibrary.catalog.SqlArrays;

import com.personallibrary.organization.internal.TagRepository;
import com.personallibrary.shared.ApiException;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The tag vocabulary: list with usage, create, rename (onto an existing name: merge), describe, delete. Attaching tags
 * to books is {@link BookTagging}.
 */
@Service
public class TagService {

    public static final int DESCRIPTION_MAX = 500;
    public static final int DEFAULT_PAGE_SIZE = 100;
    public static final int MAX_PAGE_SIZE = 500;
    public static final int MAX_IDS = 50;

    /** A tag with the number of catalog-ready books that show it. */
    public record TagView(UUID id, String name, String description, TagSource origin, long bookCount) {
    }

    /** One page of tags by name; {@code nextCursor} is null on the last page. */
    public record TagPage(List<TagView> items, String nextCursor) {
    }

    private final TagRepository tags;
    private final JdbcClient jdbc;
    private final CardFacetProjector facets;
    private final CollectionService collections;

    TagService(TagRepository tags, JdbcClient jdbc, CardFacetProjector facets, CollectionService collections) {
        this.collections = collections;
        this.tags = tags;
        this.jdbc = jdbc;
        this.facets = facets;
    }

    /**
     * Tags by name, keyset-paged; with {@code text}, only those whose name contains it or resembles it (typos
     * tolerated).
     *
     * @param cursor {@code nextCursor} of the previous page (same text)
     * @param limit  1 to {@value #MAX_PAGE_SIZE}
     * @throws ApiException {@code LIMIT_INVALID}, {@code CURSOR_INVALID} (400)
     */
    public TagPage list(String text, String cursor, int limit) {
        if (limit < 1 || limit > MAX_PAGE_SIZE) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "LIMIT_INVALID",
                    "The limit must be between 1 and " + MAX_PAGE_SIZE);
        }
        String query = text == null || Tag.displayName(text).isEmpty() ? null : Tag.normalize(text);
        String[] position = cursor == null ? null : decode(cursor);
        Map<String, Object> params = new HashMap<>();
        params.put("limit", limit + 1);
        StringBuilder sql = new StringBuilder("SELECT t.id, t.name, t.normalized_name, t.description, t.origin,"
                + " (SELECT count(*) FROM book_card c WHERE c.tag_ids @> ARRAY[t.id]) AS books FROM tag t WHERE "
                + TagVocabulary.VISIBLE);
        if (query != null) {
            sql.append(" AND (position(:q IN t.normalized_name) > 0 OR t.normalized_name % :q)");
            params.put("q", query);
        }
        if (position != null) {
            sql.append(" AND (t.normalized_name, t.id) > (:afterName, :afterId)");
            params.put("afterName", position[0]);
            params.put("afterId", UUID.fromString(position[1]));
        }
        sql.append(" ORDER BY t.normalized_name, t.id LIMIT :limit");
        List<String[]> keys = new ArrayList<>();
        List<TagView> items = new ArrayList<>(jdbc.sql(sql.toString()).params(params).query((rs, row) -> {
            keys.add(new String[] {rs.getString("normalized_name"), rs.getString("id")});
            return new TagView(rs.getObject("id", UUID.class), rs.getString("name"), rs.getString("description"),
                    TagSource.valueOf(rs.getString("origin")), rs.getLong("books"));
        }).list());
        if (items.size() <= limit) {
            return new TagPage(List.copyOf(items), null);
        }
        return new TagPage(List.copyOf(items.subList(0, limit)), encode(keys.get(limit - 1)));
    }

    /**
     * The tags with the given ids (those that exist), by name; how a client resolves the labels of ids it holds.
     *
     * @throws ApiException {@code TAG_INVALID} (400) for more than {@value #MAX_IDS} ids
     */
    public List<TagView> byIds(Collection<UUID> ids) {
        if (ids.size() > MAX_IDS) {
            throw BookTagging.invalid("At most " + MAX_IDS + " tags can be asked for by id");
        }
        if (ids.isEmpty()) {
            return List.of();
        }
        return jdbc.sql("SELECT t.id, t.name, t.description, t.origin, (SELECT count(*) FROM book_card c"
                + " WHERE c.tag_ids @> ARRAY[t.id]) AS books FROM tag t WHERE t.id = ANY (CAST(:ids AS uuid[]))"
                + " ORDER BY t.normalized_name, t.id").param("ids", SqlArrays.uuids(ids))
                .query((rs, row) -> new TagView(rs.getObject("id", UUID.class), rs.getString("name"),
                        rs.getString("description"), TagSource.valueOf(rs.getString("origin")), rs.getLong("books")))
                .list();
    }

    private static String encode(String[] key) {
        return Base64.getUrlEncoder().withoutPadding()
                .encodeToString((URLEncoder.encode(key[0], StandardCharsets.UTF_8) + "|" + key[1])
                        .getBytes(StandardCharsets.UTF_8));
    }

    private static String[] decode(String cursor) {
        try {
            String[] parts = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8).split("[|]", -1);
            if (parts.length != 2) {
                throw new IllegalArgumentException();
            }
            UUID.fromString(parts[1]);
            return new String[] {URLDecoder.decode(parts[0], StandardCharsets.UTF_8), parts[1]};
        } catch (RuntimeException e) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "CURSOR_INVALID", "The cursor is not valid");
        }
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
        jdbc.sql("DELETE FROM tag_tombstone WHERE normalized_name = :key").param("key", tag.normalizedName()).update();
        return view(tag);
    }

    /**
     * Renames and/or describes a tag. Renaming it onto the name of another tag (case, accents and spacing ignored)
     * merges the two: the other tag survives with its name, description and origin, receives the books of this tag
     * (see {@link TagMerge}), and this tag is gone; the result is the surviving tag, so its id differs from
     * {@code id}. A description sent with the merge replaces the survivor's.
     *
     * @param name        null leaves the name
     * @param description null leaves it, an empty text clears it
     * @throws ApiException {@code TAG_NOT_FOUND} (404), {@code TAG_INVALID} (400), {@code TAG_CONFLICT} (409)
     */
    @Transactional
    public TagView update(UUID id, String name, String description) {
        Tag tag = find(id);
        Tag survivor = tag;
        if (name != null) {
            Tag renamed = tag.renamed(checkedName(name));
            Tag clash = tags.findByNormalizedName(renamed.normalizedName()).filter(t -> !t.id().equals(id))
                    .orElse(null);
            if (clash != null) {
                survivor = clash;
                List<UUID> affected = TagMerge.apply(jdbc, id, clash.id());
                facets.refresh(affected);
                collections.tagMerged(id, clash.id());
                if (description == null) {
                    return view(clash);
                }
            } else {
                survivor = renamed;
            }
        }
        if (description != null) {
            survivor = survivor.withDescription(checkedDescription(description));
        }
        try {
            survivor = tags.save(survivor);
        } catch (DuplicateKeyException | OptimisticLockingFailureException e) {
            throw new ApiException(HttpStatus.CONFLICT, "TAG_CONFLICT", "The tag was changed meanwhile; try again");
        }
        // the owner took an interest in the tag: the model never removes it
        jdbc.sql("UPDATE tag SET owner_touched = true WHERE id = :id").param("id", survivor.id()).update();
        return view(survivor);
    }

    /** Deletes the tag and removes it from every book. @throws ApiException {@code TAG_NOT_FOUND} (404) */
    @Transactional
    public void delete(UUID id) {
        Tag tag = find(id);
        List<UUID> bookIds = jdbc.sql("SELECT DISTINCT book_id FROM book_tag WHERE tag_id = :id").param("id", id)
                .query(UUID.class).list();
        jdbc.sql("DELETE FROM book_tag WHERE tag_id = :id").param("id", id).update();
        tags.delete(tag);
        // remembered, so that a later classification run does not create the label again
        jdbc.sql("INSERT INTO tag_tombstone (normalized_name) VALUES (:key) ON CONFLICT DO NOTHING")
                .param("key", tag.normalizedName()).update();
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
        return BookTagging.checkedName(name);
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
