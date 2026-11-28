package com.personallibrary.knowledge.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import com.personallibrary.organization.CategoryService.CategoryNode;
import com.personallibrary.organization.CategorySuggestions.Proposal;

import org.junit.jupiter.api.Test;

/** The pure rules around the decisions: cleaning the proposals and when a proposed shelf becomes a suggestion. */
class TagCanonicalisationTest {

    private static CategoryNode node(String name, CategoryNode... children) {
        return new CategoryNode(java.util.UUID.randomUUID(), null, name, 0, 0, List.of(children));
    }

    @Test
    void theSuggestionRuleProposesOnlyWhatDoesNotExistAndWasNotAssignedThatDeep() {
        CategoryNode computing = node("Computing", node("Software engineering"));
        List<CategoryNode> tree = List.of(computing);

        // the whole path exists: nothing to suggest
        assertThat(ClassifyStage.suggestion(List.of("computing", "software ENGINEERING"), tree, null, null, false))
                .isEmpty();
        // nothing fits and the shelf is new
        assertThat(ClassifyStage.suggestion(List.of("Gardening", "Herbs"), tree, null, null, false))
                .containsExactly(new Proposal("Gardening", "Herbs"));
        assertThat(ClassifyStage.suggestion(List.of("Gardening"), tree, null, null, false))
                .containsExactly(new Proposal(null, "Gardening"));
        // the top level was chosen and it is the proposed one: only the subcategory is suggested
        assertThat(ClassifyStage.suggestion(List.of("Computing", "Data science"), tree, "Computing", null, true))
                .containsExactly(new Proposal("Computing", "Data science"));
        // the decision chose another shelf than the proposal: that answer stands
        assertThat(ClassifyStage.suggestion(List.of("Gardening", "Herbs"), tree, "Computing", null, true)).isEmpty();
        // a subcategory was assigned: done
        assertThat(ClassifyStage.suggestion(List.of("Computing", "Data science"), tree, "Computing", "Other", true))
                .isEmpty();
        assertThat(ClassifyStage.suggestion(List.of(), tree, null, null, false)).isEmpty();
    }

    @Test
    void proposalsAreCleanedAndBoundedAndDuplicatesByFoldingAreDropped() throws Exception {
        ClassifyStage stage = new ClassifyStage(null, null, null, null, null, null, null, null, null, null,
                tools.jackson.databind.json.JsonMapper.builder().build());
        StringBuilder labels = new StringBuilder();
        for (int i = 0; i < 12; i++) {
            labels.append("{\"label\":\"Label ").append(i).append("\",\"description\":\"d\"},");
        }
        String answer = "{\"tags\":[{\"label\":\"  Domain-driven   design \",\"description\":\"x\"},"
                + "{\"label\":\"DOMAIN-DRIVEN DESIGN\",\"description\":\"dup\"},{\"label\":\"\",\"description\":\"\"},"
                + labels + "{\"label\":\"" + "x".repeat(80) + "\",\"description\":\"too long\"}],"
                + "\"categoryPath\":[\"Computing\",\"computing\",\"Third\"]}";

        ClassifyStage.Proposed proposed = stage.parse(answer);

        assertThat(proposed.tags()).hasSize(ClassifyRules.MAX_PROPOSALS);
        assertThat(proposed.tags().get(0).label()).isEqualTo("Domain-driven design");
        assertThat(proposed.tags()).extracting(ClassifyStage.Proposal::label).doesNotContain("");
        assertThat(proposed.categoryPath()).containsExactly("Computing");
    }
}
