package com.personallibrary.organization;

import java.util.Collection;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * The tags of one book, with the rules that keep owner tags and model tags apart (immutable; every change returns
 * a new value). A book has at most one row per tag and source.
 *
 * <ul>
 *   <li>A tag is <em>visible</em> when at least one of its rows is not rejected.</li>
 *   <li>Removing a tag deletes the owner's row and marks the model's row {@code rejectedByUser}: the model row
 *       stays, so the model can never bring the tag back ({@link #withModelTag} ignores a rejected tag).</li>
 *   <li>Adding a tag by the owner adds an owner row and never touches a model row: the tag then shows as the
 *       owner's ({@code USER}), and if the owner removes it later the model row is what stays, rejected.</li>
 *   <li>The owner can restore a tag they removed: the rejection is lifted and the tag is shown again with its
 *       model provenance.</li>
 * </ul>
 */
public final class BookTags {

    private final Set<BookTag> rows;

    private BookTags(Set<BookTag> rows) {
        this.rows = Set.copyOf(rows);
    }

    public static BookTags of(Collection<BookTag> rows) {
        return new BookTags(new HashSet<>(rows));
    }

    public Set<BookTag> rows() {
        return rows;
    }

    /** The tags the book shows. */
    public Set<UUID> visibleTagIds() {
        return rows.stream().filter(r -> !r.rejectedByUser()).map(BookTag::tagId).collect(Collectors.toSet());
    }

    /** The model tags the owner removed; they stay hidden until restored. */
    public Set<UUID> rejectedTagIds() {
        Set<UUID> visible = visibleTagIds();
        return rows.stream().filter(BookTag::rejectedByUser).map(BookTag::tagId).filter(id -> !visible.contains(id))
                .collect(Collectors.toSet());
    }

    /** The owner takes back a tag they removed. */
    public BookTags restored(UUID tagId) {
        Set<BookTag> next = new HashSet<>();
        for (BookTag row : rows) {
            if (row.tagId().equals(tagId) && row.rejectedByUser()) {
                next.add(new BookTag(tagId, row.source(), row.confidence(), false, row.llmCallId()));
            } else {
                next.add(row);
            }
        }
        return new BookTags(next);
    }

    public BookTags withUserTag(UUID tagId) {
        Set<BookTag> next = new HashSet<>(rows);
        next.add(BookTag.byUser(tagId));
        return new BookTags(next);
    }

    /** The owner removes a tag from the book. */
    public BookTags without(UUID tagId) {
        Set<BookTag> next = new HashSet<>();
        for (BookTag row : rows) {
            if (!row.tagId().equals(tagId)) {
                next.add(row);
            } else if (row.source() == TagSource.MODEL) {
                next.add(new BookTag(tagId, TagSource.MODEL, row.confidence(), true, row.llmCallId()));
            }
        }
        return new BookTags(next);
    }

    /** The model assigns a tag; a tag the owner removed before is not assigned again. */
    public BookTags withModelTag(UUID tagId, Double confidence, UUID llmCallId) {
        boolean rejected = rows.stream()
                .anyMatch(r -> r.tagId().equals(tagId) && r.source() == TagSource.MODEL && r.rejectedByUser());
        if (rejected) {
            return this;
        }
        Set<BookTag> next = new HashSet<>();
        for (BookTag row : rows) {
            if (!(row.tagId().equals(tagId) && row.source() == TagSource.MODEL)) {
                next.add(row);
            }
        }
        next.add(new BookTag(tagId, TagSource.MODEL, confidence, false, llmCallId));
        return new BookTags(next);
    }
}
