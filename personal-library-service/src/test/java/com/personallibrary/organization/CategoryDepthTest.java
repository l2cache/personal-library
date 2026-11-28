package com.personallibrary.organization;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.UUID;

import com.personallibrary.shared.ApiException;

import org.junit.jupiter.api.Test;

class CategoryDepthTest {

    private final Category science = Category.create(null, "Science", 0);
    private final Category physics = Category.create(science.id(), "Physics", 0);
    private final Category art = Category.create(null, "Art", 1);
    private final CategoryTree tree = new CategoryTree(List.of(science, physics, art));

    private static String code(Throwable t) {
        return ((ApiException) t).code();
    }

    @Test
    void aSubcategoryCannotHaveSubcategories() {
        assertThatThrownBy(() -> tree.checkCreate(physics.id(), "Optics"))
                .satisfies(t -> assertThat(code(t)).isEqualTo("CATEGORY_TOO_DEEP"));
        assertThatCode(() -> tree.checkCreate(science.id(), "Chemistry")).doesNotThrowAnyException();
        assertThatCode(() -> tree.checkCreate(null, "History")).doesNotThrowAnyException();
    }

    @Test
    void aCategoryWithSubcategoriesCannotBecomeOne() {
        assertThatThrownBy(() -> tree.checkMove(science.id(), art.id()))
                .satisfies(t -> assertThat(code(t)).isEqualTo("CATEGORY_TOO_DEEP"));
        assertThatCode(() -> tree.checkMove(art.id(), science.id())).doesNotThrowAnyException();
        assertThatCode(() -> tree.checkMove(physics.id(), null)).doesNotThrowAnyException();
        assertThatCode(() -> tree.checkMove(physics.id(), art.id())).doesNotThrowAnyException();
    }

    @Test
    void aCategoryCannotBeUnderASubcategoryOrItself() {
        assertThatThrownBy(() -> tree.checkMove(art.id(), physics.id()))
                .satisfies(t -> assertThat(code(t)).isEqualTo("CATEGORY_TOO_DEEP"));
        assertThatThrownBy(() -> tree.checkMove(art.id(), art.id()))
                .satisfies(t -> assertThat(code(t)).isEqualTo("CATEGORY_INVALID"));
    }

    @Test
    void siblingNamesAreUniqueIgnoringCase() {
        assertThatThrownBy(() -> tree.checkCreate(null, "  science "))
                .satisfies(t -> assertThat(code(t)).isEqualTo("CATEGORY_EXISTS"));
        assertThatCode(() -> tree.checkCreate(art.id(), "Physics")).doesNotThrowAnyException(); // another parent
        assertThatThrownBy(() -> tree.checkRename(art.id(), "SCIENCE"))
                .satisfies(t -> assertThat(code(t)).isEqualTo("CATEGORY_EXISTS"));
        assertThatCode(() -> tree.checkRename(art.id(), "ART")).doesNotThrowAnyException(); // itself
    }

    @Test
    void namesAreValidatedAndUnknownIdsAreNotFound() {
        assertThatThrownBy(() -> CategoryTree.checkName(" "))
                .satisfies(t -> assertThat(code(t)).isEqualTo("CATEGORY_INVALID"));
        assertThatThrownBy(() -> CategoryTree.checkName("x".repeat(101))).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> tree.require(UUID.randomUUID()))
                .satisfies(t -> assertThat(code(t)).isEqualTo("CATEGORY_NOT_FOUND"));
    }

    @Test
    void ancestorsAndSubtreeFollowTheTwoLevels() {
        assertThat(tree.withAncestors(List.of(physics.id()))).containsExactlyInAnyOrder(physics.id(), science.id());
        assertThat(tree.subtree(science.id())).containsExactlyInAnyOrder(science.id(), physics.id());
        assertThat(tree.children(null)).containsExactly(science, art);
    }
}
