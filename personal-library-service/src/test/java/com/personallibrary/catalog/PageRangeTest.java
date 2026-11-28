package com.personallibrary.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;

import org.junit.jupiter.api.Test;

class PageRangeTest {

    @Test
    void parsesRangesAndSinglePages() {
        assertThat(PageRange.parse("5-8, 12")).containsExactly(new PageRange(5, 8), new PageRange(12, 12));
        assertThat(PageRange.parse(" ")).isEmpty();
        assertThat(PageRange.parse(null)).isEmpty();
    }

    @Test
    void formatsTheStoredForm() {
        assertThat(PageRange.format(List.of(new PageRange(5, 8), new PageRange(12, 12)))).isEqualTo("5-8,12");
        assertThat(PageRange.format(List.of())).isNull();
    }

    @Test
    void rejectsMalformedRanges() {
        assertThatThrownBy(() -> PageRange.parse("a-b")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> PageRange.parse("8-5")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> PageRange.parse("0")).isInstanceOf(IllegalArgumentException.class);
    }
}
