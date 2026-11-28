package com.personallibrary.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;

import com.personallibrary.shared.ApiException;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

class IdentificationRulesTest {

    private static ApiException invalid(String message) {
        return new ApiException(HttpStatus.BAD_REQUEST, "X", message);
    }

    @Test
    void isbnsAreNormalisedAndTheirCheckDigitIsVerified() {
        assertThat(IdentificationRules.isbn("978-0-321-12521-7")).isEqualTo("9780321125217");
        assertThat(IdentificationRules.isbn("ISBN 0-321-12521-5")).isEqualTo("0321125215");
        assertThat(IdentificationRules.isbn("0-8044-2957-x")).isEqualTo("080442957X");
        assertThat(IdentificationRules.isbn("978-0-321-12521-8")).isNull();
        assertThat(IdentificationRules.isbn("12345")).isNull();
        assertThat(IdentificationRules.isbn(null)).isNull();
    }

    @Test
    void languagesAreCodesNotWords() {
        assertThat(IdentificationRules.language("EN")).isEqualTo("en");
        assertThat(IdentificationRules.language("pt-br")).isEqualTo("pt-BR");
        assertThat(IdentificationRules.language("English")).isNull();
        assertThat(IdentificationRules.language("e")).isNull();
        assertThat(IdentificationRules.language("en us")).isNull();
    }

    @Test
    void yearsOutsideTheRangeAreDropped() {
        assertThat(IdentificationRules.year(2003)).isEqualTo(2003);
        assertThat(IdentificationRules.year(999)).isNull();
        assertThat(IdentificationRules.year(IdentificationRules.maxYear() + 1)).isNull();
        assertThat(IdentificationRules.year(-5)).isNull();
    }

    @Test
    void valuesFromTheModelAreCleanedNotRejected() {
        IdentificationCandidate cleaned = IdentificationRules.sanitize(new IdentificationCandidate(
                "t".repeat(900), List.of("a".repeat(300), " ", "Fine Name"), null, "e".repeat(400), "p", 1,
                "not an isbn", "English", "d".repeat(9000)));

        assertThat(cleaned.title()).hasSize(IdentificationRules.TITLE_MAX);
        assertThat(cleaned.authors()).containsExactly("a".repeat(IdentificationRules.NAME_MAX), "Fine Name");
        assertThat(cleaned.edition()).hasSize(IdentificationRules.SHORT_TEXT_MAX);
        assertThat(cleaned.year()).isNull();
        assertThat(cleaned.isbn()).isNull();
        assertThat(cleaned.language()).isNull();
        assertThat(cleaned.description()).hasSize(IdentificationRules.DESCRIPTION_MAX);
    }

    @Test
    void valuesTypedByTheOwnerAreRejectedWithAMessage() {
        assertThatThrownBy(() -> IdentificationRules.checked(IdentField.TITLE, "t".repeat(501),
                IdentificationRulesTest::invalid)).hasMessageContaining("title is longer than 500");
        assertThatThrownBy(() -> IdentificationRules.checked(IdentField.ISBN, "123",
                IdentificationRulesTest::invalid)).hasMessageContaining("ISBN");
        assertThatThrownBy(() -> IdentificationRules.checked(IdentField.LANGUAGE, "english",
                IdentificationRulesTest::invalid)).hasMessageContaining("language");
        assertThatThrownBy(() -> IdentificationRules.checkedYear(3000, IdentificationRulesTest::invalid))
                .hasMessageContaining("between");
        assertThat(IdentificationRules.checked(IdentField.ISBN, "978-0-321-12521-7",
                IdentificationRulesTest::invalid)).isEqualTo("9780321125217");
    }
}
