package com.personallibrary.model.internal;

import static com.personallibrary.model.internal.DecisionFiles.file;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;

class DecisionFileParserTest {

    private static String body(String question) {
        return "## State\nx\n\n## Question " + question + "\nq?\n";
    }

    @Test
    void readsEveryKey() {
        DecisionSpec spec = DecisionFiles.spec(DecisionFiles.FULL);

        assertThat(spec.questions()).containsOnlyKeys("applies", "kind", "same-as", "overlap");
        assertThat(spec.state()).startsWith("Title:");

        DecisionSpec.Question applies = spec.questions().get("applies");
        assertThat(applies.type()).isEqualTo(DecisionSpec.Type.YES_NO);
        assertThat(applies.forEach()).isEqualTo("candidates");
        assertThat(applies.criteriaYes()).contains("{{item.name}}");
        assertThat(applies.criteriaNo()).isEqualTo("Only mentioned in passing.");
        assertThat(applies.acceptAt()).isEqualTo(0.70);
        assertThat(applies.acceptAtFor("openai")).isEqualTo(0.75);
        assertThat(applies.acceptAtFor("typesafe")).isEqualTo(0.70);

        DecisionSpec.Question sameAs = spec.questions().get("same-as");
        assertThat(sameAs.optionsFrom()).isEqualTo("item.candidates");
        assertThat(sameAs.optionName()).isEqualTo("{{key}}");
        assertThat(sameAs.options()).containsOnlyKeys("NEW");
        assertThat(sameAs.abstain()).isEqualTo("NEW");

        DecisionSpec.Question overlap = spec.questions().get("overlap");
        assertThat(overlap.levels()).extracting(DecisionSpec.Level::label)
                .containsExactly("unrelated", "same-topic", "overlapping", "near-duplicate");
        assertThat(overlap.minLevel()).isEqualTo(2);
        assertThat(spec.questions().get("kind").options().keySet()).containsExactly("CHAPTER", "BACK_MATTER");
    }

    @Test
    void acceptAtDefaultsWhenOmitted() {
        String file = file("questions:\n  q: { type: yes-no }\n", body("q"));

        assertThat(DecisionFiles.spec(file).questions().get("q").acceptAt()).isEqualTo(0.5);
    }

    @Test
    void choiceNeedsTwoToTwoHundredFiftyFiveStaticOptions() {
        String one = file("questions:\n  q:\n    type: choice\n    options: { A: a }\n", body("q"));
        String many = file("questions:\n  q:\n    type: choice\n    options: { " + options(256) + " }\n", body("q"));
        String max = file("questions:\n  q:\n    type: choice\n    options: { " + options(255) + " }\n", body("q"));

        assertThat(DecisionFiles.problems(one)).anyMatch(p -> p.contains("2 to 255 options"));
        assertThat(DecisionFiles.problems(many)).anyMatch(p -> p.contains("2 to 255 options"));
        assertThat(DecisionFiles.problems(max)).isEmpty();
    }

    @Test
    void scoreNeedsTwoToTenLevels() {
        String oneLevel = file("questions:\n  q:\n    type: score\n    levels: [ { label: a } ]\n", body("q"));
        String elevenLevels = file("questions:\n  q:\n    type: score\n    levels: [ " + levels(11) + " ]\n",
                body("q"));
        String tenLevels = file("questions:\n  q:\n    type: score\n    levels: [ " + levels(10) + " ]\n",
                body("q"));

        assertThat(DecisionFiles.problems(oneLevel)).anyMatch(p -> p.contains("2 to 10 levels"));
        assertThat(DecisionFiles.problems(elevenLevels)).anyMatch(p -> p.contains("2 to 10 levels"));
        assertThat(DecisionFiles.problems(tenLevels)).isEmpty();
    }

    @Test
    void aQuestionWithoutItsBodySectionIsReported() {
        String file = file("questions:\n  a: { type: yes-no }\n  b: { type: yes-no }\n",
                "## State\nx\n\n## Question a\nq?\n");

        assertThat(DecisionFiles.problems(file)).anyMatch(p -> p.contains("question 'b' has no '## Question b'"));
    }

    @Test
    void aMissingStateSectionIsReported() {
        String file = file("questions:\n  a: { type: yes-no }\n", "## Question a\nq?\n");

        assertThat(DecisionFiles.problems(file)).anyMatch(p -> p.contains("## State"));
    }

    @Test
    void aBodySectionWithoutQuestionIsReported() {
        String file = file("questions:\n  a: { type: yes-no }\n",
                "## State\nx\n\n## Question a\nq?\n\n## Question ghost\nboo\n");

        assertThat(DecisionFiles.problems(file)).anyMatch(p -> p.contains("ghost"));
    }

    @Test
    void abstainMustNameAStaticOption() {
        String file = file("questions:\n  q:\n    type: choice\n    options: { A: a, B: b }\n    abstain: NOPE\n",
                body("q"));

        assertThat(DecisionFiles.problems(file))
                .anyMatch(p -> p.contains("abstain must name one of the static options"));
    }

    @Test
    void thresholdsMustBeBetweenZeroAndOne() {
        String file = file("questions:\n  q:\n    type: yes-no\n    accept-at: 1.5\n"
                + "    accept-at-by-vendor: { openai: -0.1 }\n", body("q"));

        List<String> problems = DecisionFiles.problems(file);

        assertThat(problems).anyMatch(p -> p.contains("accept-at must be a number between 0 and 1"));
        assertThat(problems).anyMatch(p -> p.contains("accept-at-by-vendor.openai"));
    }

    @Test
    void unknownTypeAndKeysAreReported() {
        String file = file("questions:\n  a: { type: maybe }\n  b: { type: yes-no, colour: red }\n",
                "## State\nx\n\n## Question a\nq?\n\n## Question b\nq?\n");

        List<String> problems = DecisionFiles.problems(file);

        assertThat(problems).anyMatch(p -> p.contains("type must be one of yes-no, choice, score"));
        assertThat(problems).anyMatch(p -> p.contains("unknown key 'colour'"));
    }

    @Test
    void keysOfTheWrongTypeAreReported() {
        String file = file("questions:\n  q: { type: yes-no, options: { A: a }, levels: [ { label: x } ], "
                + "min-level: 1 }\n", body("q"));

        List<String> problems = DecisionFiles.problems(file);

        assertThat(problems).anyMatch(p -> p.contains("options belongs to choice questions only"));
        assertThat(problems).anyMatch(p -> p.contains("levels belongs to score questions only"));
        assertThat(problems).anyMatch(p -> p.contains("min-level belongs to score questions only"));
    }

    @Test
    void minLevelMustBeALevelIndex() {
        String file = file("questions:\n  q:\n    type: score\n    levels: [ { label: a }, { label: b } ]\n"
                + "    min-level: 2\n", body("q"));

        assertThat(DecisionFiles.problems(file)).anyMatch(p -> p.contains("min-level must be a level index"));
    }

    @Test
    void questionNamesCannotCollideWithGeneratedNames() {
        String file = file("questions:\n  applies-1: { type: yes-no }\n", body("applies-1"));

        assertThat(DecisionFiles.problems(file)).anyMatch(p -> p.contains("question name 'applies-1'"));
    }

    private static String options(int count) {
        return IntStream.rangeClosed(1, count).mapToObj(i -> "o" + i + ": d").collect(Collectors.joining(", "));
    }

    private static String levels(int count) {
        return IntStream.rangeClosed(1, count).mapToObj(i -> "{ label: l" + i + " }")
                .collect(Collectors.joining(", "));
    }
}
