package com.personallibrary.catalog;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;

/** A field has a provenance only while it has a value. */
class IdentificationProvenanceTest {

    @Test
    void aMissingYearHasNoSourceAndAGivenYearKeepsIt() {
        IdentificationCandidate noYear = new IdentificationCandidate("Title", List.of(), null, null, null, null, null,
                null, null);
        Identification merged = IdentificationMerge.merge(IdentificationCandidate.NONE, noYear,
                IdentificationCandidate.NONE, "file").identification();
        assertThat(merged.publicationYear()).isNull();
        assertThat(merged.yearSource()).isNull();

        IdentificationCandidate withYear = new IdentificationCandidate("Title", List.of(), null, null, null, 2022, null,
                null, null);
        Identification again = IdentificationMerge.merge(IdentificationCandidate.NONE, withYear,
                IdentificationCandidate.NONE, "file").identification();
        assertThat(again.publicationYear()).isEqualTo(2022);
        assertThat(again.yearSource()).isEqualTo(FieldSource.MODEL);
    }
}
