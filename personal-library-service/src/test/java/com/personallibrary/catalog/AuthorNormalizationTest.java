package com.personallibrary.catalog;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class AuthorNormalizationTest {

    @Test
    void caseSpacingAndAccentsDoNotMakeAuthorsDifferent() {
        assertThat(Author.normalize("  José   García ")).isEqualTo(Author.normalize("jose garcia"));
        assertThat(Author.normalize("Ольга Ёлкина")).isEqualTo(Author.normalize("ольга елкина"));
        assertThat(Author.normalize("Αθανάσιος")).isEqualTo(Author.normalize("Αθανασιος"));
    }

    @Test
    void spacingInInitialsDoesNotMatter() {
        assertThat(Author.normalize("J.R.R. Tolkien")).isEqualTo(Author.normalize("J. R. R. Tolkien"));
        assertThat(Author.normalize("J R R Tolkien")).isEqualTo(Author.normalize("J.R.R.Tolkien"));
    }

    @Test
    void combiningMarksAreKeptWhereTheyAreSignificant() {
        // Devanagari: the vowel signs make different letters, so these two names must stay different.
        assertThat(Author.normalize("कि")).isNotEqualTo(Author.normalize("क"));
        // Arabic and Hebrew points and Thai tone marks likewise.
        assertThat(Author.normalize("مُحَمَّد")).isNotEqualTo(Author.normalize("محمد"));
        assertThat(Author.normalize("ก่า")).isNotEqualTo(Author.normalize("กา"));
        // A Latin name inside a Devanagari one does not leak the folding rule into the next script.
        assertThat(Author.normalize("Zoë कि")).isEqualTo("zoe कि");
    }

    @Test
    void anAuthorSortsBySurname() {
        assertThat(Author.sortName("Eric Evans")).isEqualTo("Evans, Eric");
        assertThat(Author.sortName("Plato")).isEqualTo("Plato");
    }
}
