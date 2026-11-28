package com.personallibrary.catalog;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class DisplayNameTest {

    @Test
    void stripsDirectoriesOfEitherSeparator() {
        assertThat(UploadService.displayName("C:\\fakepath\\My Book.pdf")).isEqualTo("My Book.pdf");
        assertThat(UploadService.displayName("a/b/c.pdf")).isEqualTo("c.pdf");
    }

    @Test
    void neverEmpty() {
        assertThat(UploadService.displayName(null)).isEqualTo("book.pdf");
        assertThat(UploadService.displayName("")).isEqualTo("book.pdf");
        assertThat(UploadService.displayName("  ")).isEqualTo("book.pdf");
        assertThat(UploadService.displayName("folder/")).isEqualTo("book.pdf");
        assertThat(UploadService.displayName("C:\\dir\\")).isEqualTo("book.pdf");
    }
}
