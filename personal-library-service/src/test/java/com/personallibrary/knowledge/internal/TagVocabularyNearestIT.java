package com.personallibrary.knowledge.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import com.personallibrary.organization.TagVocabulary;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** The "nearest tags" lookup uses the trigram index and a per-statement threshold, and finds what it should. */
class TagVocabularyNearestIT extends AbstractClassifyIT {

    @Autowired
    TagVocabulary vocabulary;

    @Test
    void findsNearNamesAndLeavesTheSessionThresholdAlone() {
        tagService.create("Domain-driven design", null);
        tagService.create("Domain modelling", null);
        tagService.create("Cooking", null);
        for (int i = 0; i < 300; i++) {
            tagService.create("Filler subject " + i, null);
        }

        List<String> near = vocabulary.nearest("Domain driven designs", 5, 0.4).stream().map(t -> t.name()).toList();

        assertThat(near).contains("Domain-driven design").doesNotContain("Cooking");
        // set per statement (transaction-local): the default of the connection is back afterwards
        assertThat(jdbc.queryForObject("SHOW pg_trgm.similarity_threshold", String.class)).isEqualTo("0.3");
    }

    @Test
    void theLookupCanUseTheTrigramIndex() {
        for (int i = 0; i < 2000; i++) {
            tagService.create("Subject number " + i + " of the library", null);
        }
        jdbc.execute("ANALYZE tag");
        List<String> plan = jdbc.execute((java.sql.Connection c) -> {
            try (var st = c.createStatement()) {
                st.execute("SET enable_seqscan = off");
                var rs = st.executeQuery("EXPLAIN SELECT id FROM tag WHERE normalized_name % 'subject number 7'");
                StringBuilder text = new StringBuilder();
                while (rs.next()) {
                    text.append(rs.getString(1)).append('\n');
                }
                st.execute("RESET enable_seqscan");
                return List.of(text.toString());
            }
        });
        assertThat(plan.get(0)).contains("tag_name_trgm_idx");
    }
}
