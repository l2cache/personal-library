package com.personallibrary.knowledge.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

class TagTieBreakAndPromptTest {

    private static ClassifyStage.Candidate candidate(String key, boolean isNew) {
        return new ClassifyStage.Candidate(key, key, "", isNew);
    }

    @Test
    void onATieAnExistingTagBeatsANewOneThenRelevanceThenName() {
        Map<String, ClassifyStage.Candidate> candidates = new LinkedHashMap<>();
        candidates.put("newtag", candidate("newtag", true));
        candidates.put("zeta", candidate("zeta", false));
        candidates.put("alpha", candidate("alpha", false));
        candidates.put("strong", candidate("strong", true));
        List<String> relevance = List.copyOf(candidates.keySet());
        List<ClassifyStage.AcceptedTag> accepted = List.of(new ClassifyStage.AcceptedTag("newtag", 0.9),
                new ClassifyStage.AcceptedTag("alpha", 0.9), new ClassifyStage.AcceptedTag("zeta", 0.9),
                new ClassifyStage.AcceptedTag("strong", 0.95));

        List<String> order = accepted.stream().sorted(ClassifyStage.tieBreak(candidates, relevance))
                .map(ClassifyStage.AcceptedTag::key).toList();

        // the most probable first; among equals the existing ones (the more relevant "zeta" before "alpha"), then new
        assertThat(order).containsExactly("strong", "zeta", "alpha", "newtag");
    }

    @Test
    void namesAreCleanedSoAQuoteCannotBreakThePrompt() {
        assertThat(ClassifyStage.data("Evil\" name\nwith <b>tags</b> and `ticks`")).doesNotContain("\"", "`", "<", ">",
                "\n");
        assertThat(ClassifyStage.data(null)).isEmpty();
        assertThat(ClassifyStage.data("x".repeat(500))).hasSize(160);
    }
}
