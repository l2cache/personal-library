package com.personallibrary.catalog;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class UploadDisplayNameTest {

    @Test
    void controlCharactersNeverReachTheStoredName() {
        assertThat(UploadService.displayName("C:\\books\\Java\0Script\u0001 book.pdf")).isEqualTo("JavaScript book.pdf");
        assertThat(UploadService.displayName("\0\0")).isEqualTo("book.pdf");
    }

    @Test
    void ordinaryNamesAreUnchanged() {
        assertThat(UploadService.displayName("dir/My Book \u00ae.pdf")).isEqualTo("My Book \u00ae.pdf");
        assertThat(UploadService.displayName(null)).isEqualTo("book.pdf");
    }
}
