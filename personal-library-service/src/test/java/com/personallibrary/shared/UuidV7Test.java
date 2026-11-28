package com.personallibrary.shared;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;

import org.junit.jupiter.api.Test;

class UuidV7Test {

    @Test
    void generatesVersion7WithRfcVariant() {
        UUID id = UuidV7.generate();
        assertThat(id.version()).isEqualTo(7);
        assertThat(id.variant()).isEqualTo(2);
    }

    @Test
    void embedsTimestampAndSortsByTime() {
        UUID earlier = UuidV7.generate(1_700_000_000_000L);
        UUID later = UuidV7.generate(1_700_000_000_001L);
        assertThat(UuidV7.timestampOf(earlier)).isEqualTo(1_700_000_000_000L);
        assertThat(earlier.toString()).isLessThan(later.toString());
    }

    @Test
    void bookIdWrapsUuid() {
        BookId id = BookId.newId();
        assertThat(BookId.of(id.toString())).isEqualTo(id);
    }
}