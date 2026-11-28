package com.personallibrary.organization;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;

class BookTagsTest {

    private final UUID tag = UUID.randomUUID();
    private final UUID call = UUID.randomUUID();

    @Test
    void removingAModelTagRejectsItAndTheModelCannotBringItBack() {
        BookTags tags = BookTags.of(List.of()).withModelTag(tag, 0.9, call);
        assertThat(tags.visibleTagIds()).containsExactly(tag);

        BookTags removed = tags.without(tag);
        assertThat(removed.visibleTagIds()).isEmpty();
        assertThat(removed.rows()).singleElement().satisfies(r -> {
            assertThat(r.source()).isEqualTo(TagSource.MODEL);
            assertThat(r.rejectedByUser()).isTrue();
        });
        assertThat(removed.withModelTag(tag, 0.99, call).visibleTagIds()).isEmpty();
    }

    @Test
    void removingAnOwnerTagDeletesItAndKeepsNoTrace() {
        BookTags removed = BookTags.of(List.of()).withUserTag(tag).without(tag);
        assertThat(removed.rows()).isEmpty();
    }

    @Test
    void ownerAndModelRowsCoexistAndTheOwnerCanReAddARejectedTag() {
        BookTags tags = BookTags.of(List.of()).withModelTag(tag, 0.8, call).without(tag).withUserTag(tag);
        assertThat(tags.visibleTagIds()).containsExactly(tag);
        assertThat(tags.rows()).hasSize(2);
        // removing again leaves only the rejected model row
        assertThat(tags.without(tag).rows()).singleElement().satisfies(r -> assertThat(r.rejectedByUser()).isTrue());
    }

    @Test
    void aSecondModelAssignmentUpdatesTheRow() {
        BookTags tags = BookTags.of(List.of()).withModelTag(tag, 0.5, call).withModelTag(tag, 0.7, call);
        assertThat(tags.rows()).singleElement().satisfies(r -> assertThat(r.confidence()).isEqualTo(0.7));
    }
}
