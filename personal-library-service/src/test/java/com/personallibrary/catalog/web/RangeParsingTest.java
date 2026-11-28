package com.personallibrary.catalog.web;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class RangeParsingTest {

    @Test
    void parsesClosedOpenAndSuffixRanges() {
        assertThat(BookController.parseRange("bytes=0-9", 100)).containsExactly(0, 9);
        assertThat(BookController.parseRange("bytes=90-", 100)).containsExactly(90, 99);
        assertThat(BookController.parseRange("bytes=-10", 100)).containsExactly(90, 99);
        assertThat(BookController.parseRange("bytes=50-500", 100)).containsExactly(50, 99);
        assertThat(BookController.parseRange("bytes=-500", 100)).containsExactly(0, 99);
    }

    @Test
    void reportsUnsatisfiableRangesAsEmpty() {
        assertThat(BookController.parseRange("bytes=100-", 100)).isEmpty();
        assertThat(BookController.parseRange("bytes=-0", 100)).isEmpty();
    }

    @Test
    void ignoresUnsupportedOrMalformedHeaders() {
        assertThat(BookController.parseRange("items=0-1", 100)).isNull();
        assertThat(BookController.parseRange("bytes=0-1,5-6", 100)).isNull();
        assertThat(BookController.parseRange("bytes=9-3", 100)).isNull();
        assertThat(BookController.parseRange("bytes=abc", 100)).isNull();
        assertThat(BookController.parseRange("bytes=--5", 100)).isNull();
        assertThat(BookController.parseRange("bytes=+5-10", 100)).isNull();
        assertThat(BookController.parseRange("bytes=5--10", 100)).isNull();
        assertThat(BookController.parseRange("bytes=-", 100)).isNull();
        assertThat(BookController.parseRange("bytes=1-2-3", 100)).isNull();
        assertThat(BookController.parseRange("bytes=99999999999999999999-", 100)).isNull();
    }
}
