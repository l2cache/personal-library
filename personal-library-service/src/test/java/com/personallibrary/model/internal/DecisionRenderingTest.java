package com.personallibrary.model.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.personallibrary.model.ModelException;

class DecisionRenderingTest {

    private static Map<String, Object> variables() {
        return Map.of(
                "book", Map.of("title", "Domain-Driven Design"),
                "candidates", List.of(
                        Map.of("key", "t-17", "name", "Architecture", "description", "How systems are shaped"),
                        Map.of("key", "t-42", "name", "Cooking", "description", "Food")),
                "entries", List.of(Map.of("key", "e1", "title", "Index")),
                "proposals", List.of(Map.of("key", "p1", "name", "DDD", "candidates", List.of(
                        Map.of("key", "tag-1", "name", "Domain-Driven Design", "description", "Modelling"),
                        Map.of("key", "tag-2", "name", "Design Patterns", "description", "Reuse")))));
    }

    @Test
    void forEachExpandsOneQuestionPerItemAndMapsGeneratedNamesBackToItemKeys() {
        var rendered = DecisionRenderer.render(DecisionFiles.spec(DecisionFiles.FULL), variables());

        var applies = rendered.questions().stream().filter(q -> q.name().equals("applies")).toList();
        assertThat(applies).extracting(DecisionRenderer.RenderedQuestion::vendorName)
                .containsExactly("applies_0", "applies_1");
        assertThat(applies).extracting(DecisionRenderer.RenderedQuestion::itemKey).containsExactly("t-17", "t-42");
        assertThat(applies).extracting(DecisionRenderer.RenderedQuestion::key)
                .containsExactly("applies#t-17", "applies#t-42");
        assertThat(applies.get(0).instructions()).isEqualTo(
                "Does this book cover \"Architecture\"? How systems are shaped");
        assertThat(applies.get(0).whenYes()).isEqualTo("The book treats Architecture substantially.");
        assertThat(rendered.itemKeys()).containsEntry("applies", List.of("t-17", "t-42"))
                .containsEntry("kind", List.of("e1")).doesNotContainKey("overlap");
        assertThat(rendered.state()).isEqualTo("Title: Domain-Driven Design");
    }

    @Test
    void aQuestionWithoutForEachKeepsItsNameAndHasNoItemKey() {
        var rendered = DecisionRenderer.render(DecisionFiles.spec(DecisionFiles.FULL), variables());

        var overlap = rendered.questions().stream().filter(q -> q.name().equals("overlap")).findFirst().orElseThrow();
        assertThat(overlap.vendorName()).isEqualTo("overlap");
        assertThat(overlap.itemKey()).isNull();
        assertThat(overlap.key()).isEqualTo("overlap");
        assertThat(overlap.levels()).hasSize(4);
    }

    @Test
    void optionsFromAreExpandedPerItemAndStaticOptionsAreAppended() {
        var rendered = DecisionRenderer.render(DecisionFiles.spec(DecisionFiles.FULL), variables());

        var sameAs = rendered.questions().stream().filter(q -> q.name().equals("same-as")).findFirst().orElseThrow();
        assertThat(sameAs.options()).containsExactly(
                Map.entry("tag-1", "Domain-Driven Design - Modelling"),
                Map.entry("tag-2", "Design Patterns - Reuse"),
                Map.entry("NEW", "None of the listed tags means the same thing"));
        assertThat(sameAs.optionNames()).containsExactly("tag-1", "tag-2", "NEW");
    }

    @Test
    void anEmptyListYieldsNoQuestions() {
        Map<String, Object> variables = new java.util.HashMap<>(variables());
        variables.put("candidates", List.of());
        variables.put("entries", List.of());
        variables.put("proposals", List.of());

        var rendered = DecisionRenderer.render(DecisionFiles.spec(DecisionFiles.FULL), variables);

        assertThat(rendered.questions()).extracting(DecisionRenderer.RenderedQuestion::name)
                .containsExactly("overlap");
        assertThat(rendered.itemKeys().get("applies")).isEmpty();
    }

    @Test
    void duplicateItemKeysAreRejected() {
        Map<String, Object> variables = new java.util.HashMap<>(variables());
        variables.put("candidates", List.of(Map.of("key", "x", "name", "a", "description", "d"),
                Map.of("key", "x", "name", "b", "description", "d")));

        assertThatThrownBy(() -> DecisionRenderer.render(DecisionFiles.spec(DecisionFiles.FULL), variables))
                .isInstanceOf(ModelException.class).extracting("code").isEqualTo("DECISION_REQUEST_INVALID");
    }

    @Test
    void moreThanTwoHundredFiftyFiveDynamicOptionsFailAtCallTime() {
        List<Map<String, Object>> many = new ArrayList<>();
        for (int i = 0; i < 256; i++) {
            many.add(Map.of("key", "k" + i, "name", "n", "description", "d"));
        }
        Map<String, Object> variables = new java.util.HashMap<>(variables());
        variables.put("proposals", List.of(Map.of("key", "p1", "name", "DDD", "candidates", many)));

        assertThatThrownBy(() -> DecisionRenderer.render(DecisionFiles.spec(DecisionFiles.FULL), variables))
                .isInstanceOf(ModelException.class).extracting("code").isEqualTo("DECISION_TOO_MANY_OPTIONS");
    }

    @Test
    void aListThatIsNotAListIsRejected() {
        Map<String, Object> variables = new java.util.HashMap<>(variables());
        variables.put("candidates", "not a list");

        assertThatThrownBy(() -> DecisionRenderer.render(DecisionFiles.spec(DecisionFiles.FULL), variables))
                .isInstanceOf(ModelException.class).extracting("code").isEqualTo("DECISION_REQUEST_INVALID");
    }

    @Test
    void itemsThatAreStringsAreTheirOwnKeys() {
        String file = DecisionFiles.file("questions:\n  q: { type: yes-no, for-each: tags }\n",
                "## State\nx\n\n## Question q\nIs it {{item}}?\n").replace("variables: []", "variables: [tags]");

        var rendered = DecisionRenderer.render(DecisionFiles.spec(file), Map.of("tags", List.of("alpha", "beta")));

        assertThat(rendered.itemKeys().get("q")).containsExactly("alpha", "beta");
        assertThat(rendered.questions().get(1).instructions()).isEqualTo("Is it beta?");
    }

    private static String choiceFile(String options) {
        return DecisionFiles.file("questions:\n  q:\n    type: choice\n    options-from: tags\n"
                + "    option-name: \"{{key}}\"\n" + options, "## State\nx\n\n## Question q\nq?\n");
    }

    @Test
    void anEmptyOptionSourceWithAnEscapeOptionIsDecidedLocallyNotRejected() {
        var rendered = DecisionRenderer.render(DecisionFiles.spec(choiceFile(
                "    options: { NEW: none of them }\n    abstain: NEW\n")), Map.of("tags", List.of()));

        var q = rendered.questions().get(0);
        assertThat(q.options()).containsOnlyKeys("NEW");
        assertThat(q.decidedLocally()).isTrue();
    }

    @Test
    void noOptionsAtAllIsAlsoDecidedLocally() {
        var rendered = DecisionRenderer.render(DecisionFiles.spec(choiceFile("")), Map.of("tags", List.of()));

        assertThat(rendered.questions().get(0).decidedLocally()).isTrue();
        assertThat(DecisionAcceptance.local(rendered.questions().get(0)))
                .isInstanceOf(com.personallibrary.model.DecisionAnswer.Failed.class);
    }

    @Test
    void twoOptionsAreSentToTheVendor() {
        var rendered = DecisionRenderer.render(DecisionFiles.spec(choiceFile(
                "    options: { NEW: none of them }\n")), Map.of("tags", List.of(Map.of("key", "t1"))));

        assertThat(rendered.questions().get(0).decidedLocally()).isFalse();
    }

    @Test
    void specialCharactersInOptionNamesSurviveUnchanged() {
        var rendered = DecisionRenderer.render(DecisionFiles.spec(choiceFile("")), Map.of("tags",
                List.of(Map.of("key", "C++ / \"STL\": a\u00e9"), Map.of("key", "x,y {z} [w]"))));

        assertThat(rendered.questions().get(0).options().keySet())
                .containsExactly("C++ / \"STL\": a\u00e9", "x,y {z} [w]");
    }

    @Test
    void optionNamesThatDifferOnlyByWhitespaceOrUnicodeFormAreDuplicates() {
        var spec = DecisionFiles.spec(choiceFile(""));

        assertThatThrownBy(() -> DecisionRenderer.render(spec,
                Map.of("tags", List.of(Map.of("key", "Tag"), Map.of("key", " Tag ")))))
                .isInstanceOf(ModelException.class).hasMessageContaining("two options named");
        assertThatThrownBy(() -> DecisionRenderer.render(spec,
                Map.of("tags", List.of(Map.of("key", "caf\u00e9"), Map.of("key", "cafe\u0301")))))
                .isInstanceOf(ModelException.class).hasMessageContaining("two options named");
    }

    @Test
    void anOptionWithABlankNameIsRejected() {
        var spec = DecisionFiles.spec(choiceFile(""));

        assertThatThrownBy(() -> DecisionRenderer.render(spec, Map.of("tags",
                List.of(Map.of("key", "ok"), Map.of("key", "   ")))))
                .isInstanceOf(ModelException.class).hasMessageContaining("empty name");
    }
}
