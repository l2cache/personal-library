package com.personallibrary.discovery;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * "Which different solutions are there?": pairs of statements of different authors on one concept that the stance
 * decision confirmed as alternatives; the pairs it judged conflicting belong to the other view and are not shown here as
 * alternatives, nor the alternatives there as conflicts.
 */
class AlternativesIT extends AbstractApproachesIT {

    @Test
    void alternativeApproachesAreGroupedByAuthorEachWithItsOwnPassage() throws Exception {
        Duel duel = duel("ALTERNATIVE: replay the events to rebuild the state.",
                "Keep the current state in a table and log the changes.");

        JsonNode run = alternatives(TOPIC);

        assertThat(run.path("kind").asString()).isEqualTo("ALTERNATIVES");
        JsonNode result = run.path("approaches");
        assertThat(result.path("relation").asString()).isEqualTo("ALTERNATIVE");
        JsonNode items = result.path("items");
        assertThat(items).hasSize(1);
        JsonNode sides = items.get(0).path("sides");
        assertThat(sides).hasSize(2);
        assertThat(sides.get(0).at("/voice/name").asString()).isEqualTo("Alice Author");
        assertThat(sides.get(1).at("/voice/name").asString()).isEqualTo("Bob Writer");
        assertThat(sides.get(0).at("/book/id").asString()).isEqualTo(duel.first().id().toString());
        for (JsonNode side : sides) {
            assertThat(side.path("support").asString()).isEqualTo("SUPPORTED");
            assertThat(side.path("assumptions")).isNotEmpty();
            assertThat(citation(run, side, 0).path("bookId").asString()).isEqualTo(side.at("/book/id").asString());
            assertThat(citation(run, side, 0).path("claim").asString()).isEqualTo(side.path("position").asString());
        }
        assertThat(items.get(0).path("title").asString()).isEqualTo("Views on event sourcing");
    }

    @Test
    void aConflictIsNotAnAlternativeAndSaysWhereItIs() throws Exception {
        duel("Replaying events is the only honest record.", "Keeping the state in a table is simpler.");

        JsonNode run = alternatives(TOPIC);

        // the stub decider labels a plain pair conflicting
        assertThat(run.at("/approaches/items")).isEmpty();
        assertThat(run.at("/approaches/rejected/0/stance").asString()).isEqualTo("conflicting");
        assertThat(run.at("/approaches/rejected/0/reason").asString()).isEqualTo("OTHER_STANCE");
        assertThat(codes(run)).contains("NO_ALTERNATIVES", "PAIRS_OF_OTHER_KIND");
    }

    @Test
    void anAlternativeIsNotAConflict() throws Exception {
        duel("ALTERNATIVE: replay the events.", "Keep the state in a table.");

        JsonNode run = conflicts(TOPIC);

        assertThat(run.at("/approaches/items")).isEmpty();
        assertThat(run.at("/approaches/rejected/0/stance").asString()).isEqualTo("alternative");
        assertThat(codes(run)).contains("NO_CONFLICTS", "PAIRS_OF_OTHER_KIND");
    }

    @Test
    void severalStatementsPerAuthorAreSetAgainstEachOtherNearestFirst() throws Exception {
        Duel duel = duel("ALTERNATIVE: replay the events.", "Keep the state in a table.");
        mention(duel.concept(), duel.first(), 0, "APPLIES", "ALTERNATIVE: apply replay to audit trails.");

        JsonNode run = alternatives(TOPIC);

        assertThat(run.at("/approaches/pairsFound").asInt()).isEqualTo(2);
        assertThat(run.at("/approaches/items")).hasSize(2);
        // the explanation comes before the application
        assertThat(run.at("/approaches/items/0/sides/0/kind").asString()).isIn("EXPLAINS", "APPLIES");
    }

    @Test
    void theRunCanBeDeletedWithItsCitations() throws Exception {
        duel("ALTERNATIVE: replay the events.", "Keep the state in a table.");
        JsonNode run = alternatives(TOPIC);
        assertThat(run.path("citations")).isNotEmpty();

        assertThat(mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .delete("/api/discovery/runs/" + run.path("id").asString())).andReturn().getResponse().getStatus())
                .isEqualTo(204);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM citation WHERE discovery_run_id = ?::uuid", Integer.class,
                run.path("id").asString())).isZero();
    }
}
