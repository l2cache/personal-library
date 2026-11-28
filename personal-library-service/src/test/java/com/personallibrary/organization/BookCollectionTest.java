package com.personallibrary.organization;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Set;
import java.util.UUID;

import com.personallibrary.catalog.CatalogCriteria;
import com.personallibrary.shared.ApiException;

import org.junit.jupiter.api.Test;

class BookCollectionTest {

    private static final CatalogCriteria TAGGED = new CatalogCriteria(null, null, Set.of(UUID.randomUUID()), null, null,
            null, null, null, null, null);

    @Test
    void namesAreFoldedSoSpellingVariantsAreOneCollection() {
        assertThat(BookCollection.manual("  Café   Reads ", null).normalizedName())
                .isEqualTo(BookCollection.manual("cafe reads", null).normalizedName());
        assertThat(BookCollection.manual("  Café   Reads ", null).name()).isEqualTo("Café Reads");
    }

    @Test
    void aManualCollectionHasNoCriteriaAndASmartOneNeedsSome() {
        assertThat(BookCollection.manual("A", "").description()).isNull();
        assertThat(BookCollection.manual("A", null).criteria()).isNull();
        assertThat(BookCollection.smart("B", null, TAGGED).kind()).isEqualTo(CollectionKind.SMART);
        assertThatThrownBy(() -> BookCollection.smart("B", null, CatalogCriteria.NONE)).isInstanceOf(ApiException.class)
                .hasMessageContaining("at least one criterion");
        assertThatThrownBy(() -> BookCollection.smart("B", null, null)).isInstanceOf(ApiException.class);
    }

    @Test
    void onlyASmartCollectionTakesCriteria() {
        assertThatThrownBy(() -> BookCollection.manual("A", null).withCriteria(TAGGED))
                .isInstanceOf(ApiException.class).hasMessageContaining("Only a smart collection");
        assertThat(BookCollection.smart("B", null, TAGGED).withCriteria(TAGGED).criteria()).isEqualTo(TAGGED);
    }

    @Test
    void nameAndDescriptionAreLimited() {
        assertThatThrownBy(() -> BookCollection.manual("  ", null)).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> BookCollection.manual("x".repeat(BookCollection.NAME_MAX + 1), null))
                .isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> BookCollection.manual("A", "x".repeat(BookCollection.DESCRIPTION_MAX + 1)))
                .isInstanceOf(ApiException.class);
    }
}
