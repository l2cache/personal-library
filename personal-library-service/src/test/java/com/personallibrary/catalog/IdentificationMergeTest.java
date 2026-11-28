package com.personallibrary.catalog;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;

class IdentificationMergeTest {

    private static IdentificationCandidate supplied(String title, String... authors) {
        return new IdentificationCandidate(title, List.of(authors), null, null, null, null, null, null, null);
    }

    private static final IdentificationCandidate MODEL = new IdentificationCandidate("Model Title",
            List.of("Model Author"), "Model Subtitle", "2nd", "Model Press", 1999, "9780000000002", "en",
            "Model description");
    private static final IdentificationCandidate PDF = new IdentificationCandidate("Pdf Title",
            List.of("Pdf Author"), null, null, "Pdf Publisher", null, null, null, null);

    @Test
    void userFieldsAreNeverOverwritten() {
        var result = IdentificationMerge.merge(supplied("My Title", "My Author"), MODEL, PDF, "file");

        assertThat(result.identification().title()).isEqualTo("My Title");
        assertThat(result.identification().titleSource()).isEqualTo(FieldSource.USER);
        assertThat(result.authors()).containsExactly("My Author");
        assertThat(result.authorsSource()).isEqualTo(FieldSource.USER);
        // Fields the owner did not supply come from the model, which outranks the PDF properties.
        assertThat(result.identification().subtitle()).isEqualTo("Model Subtitle");
        assertThat(result.identification().subtitleSource()).isEqualTo(FieldSource.MODEL);
        assertThat(result.identification().publisher()).isEqualTo("Model Press");
    }

    @Test
    void onlyTheSuppliedFieldIsKeptWhenTheOtherComesFromTheModel() {
        var result = IdentificationMerge.merge(supplied("My Title"), MODEL, PDF, "file");

        assertThat(result.identification().title()).isEqualTo("My Title");
        assertThat(result.identification().titleSource()).isEqualTo(FieldSource.USER);
        assertThat(result.authors()).containsExactly("Model Author");
        assertThat(result.authorsSource()).isEqualTo(FieldSource.MODEL);
    }

    @Test
    void pdfPropertiesFillWhatTheModelDidNotKnow() {
        IdentificationCandidate sparse = new IdentificationCandidate(null, List.of(), null, null, null, null, null,
                null, null);
        var result = IdentificationMerge.merge(IdentificationCandidate.NONE, sparse, PDF, "file");

        assertThat(result.identification().title()).isEqualTo("Pdf Title");
        assertThat(result.identification().titleSource()).isEqualTo(FieldSource.PDF_METADATA);
        assertThat(result.identification().publisher()).isEqualTo("Pdf Publisher");
        assertThat(result.authors()).containsExactly("Pdf Author");
        assertThat(result.authorsSource()).isEqualTo(FieldSource.PDF_METADATA);
    }

    @Test
    void theFileNameIsTheLastResortForTheTitle() {
        var result = IdentificationMerge.merge(IdentificationCandidate.NONE, IdentificationCandidate.NONE,
                IdentificationCandidate.NONE, "My Scan");

        assertThat(result.identification().title()).isEqualTo("My Scan");
        assertThat(result.identification().titleSource()).isEqualTo(FieldSource.FILENAME);
        assertThat(result.authors()).isEmpty();
        assertThat(result.authorsSource()).isNull();
        assertThat(result.identification().subtitleSource()).isNull();
    }

    @Test
    void blankSuppliedValuesCountAsNotSupplied() {
        var result = IdentificationMerge.merge(supplied("   ", " "), MODEL, PDF, "file");

        assertThat(result.identification().title()).isEqualTo("Model Title");
        assertThat(result.authors()).containsExactly("Model Author");
    }

    @Test
    void theModelIsSkippedOnlyWhenTitleAndAuthorsAreBothSupplied() {
        assertThat(IdentificationMerge.needsModel(supplied("T", "A"))).isFalse();
        assertThat(IdentificationMerge.needsModel(supplied("T"))).isTrue();
        assertThat(IdentificationMerge.needsModel(supplied(null, "A"))).isTrue();
        assertThat(IdentificationMerge.needsModel(supplied("  ", "A"))).isTrue();
        assertThat(IdentificationMerge.needsModel(IdentificationCandidate.NONE)).isTrue();
    }

    @Test
    void duplicateAuthorNamesAreCollapsed() {
        var result = IdentificationMerge.merge(supplied("T", "Eric Evans", "eric evans", "Martin Fowler"),
                IdentificationCandidate.NONE, IdentificationCandidate.NONE, "file");

        assertThat(result.authors()).containsExactly("Eric Evans", "Martin Fowler");
    }

    @Test
    void authorPropertiesAreSplit() {
        assertThat(IdentificationMerge.splitAuthors("A. Smith; B. Jones")).containsExactly("A. Smith", "B. Jones");
        assertThat(IdentificationMerge.splitAuthors("Kent Beck and Cynthia Andres")).containsExactly("Kent Beck",
                "Cynthia Andres");
        assertThat(IdentificationMerge.splitAuthors("  ")).isEmpty();
        assertThat(IdentificationMerge.splitAuthors(null)).isEmpty();
    }
}
