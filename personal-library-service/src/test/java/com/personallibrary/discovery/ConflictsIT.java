package com.personallibrary.discovery;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * "Where do the authors disagree?": pairs of statements of different authors on one concept, confirmed by the stance
 * decision as conflicting, each side with its own passage; pairs of another stance are never presented as conflicts and
 * every empty result says why.
 */
class ConflictsIT extends AbstractApproachesIT {

    @Test
    void bothSidesOfAConflictHaveTheirOwnPassagesAndAssumptions() throws Exception {
        Duel duel = duel("Replaying events is the only honest record of what happened.",
                "Keeping the current state in a table is simpler than replaying events.");

        JsonNode run = conflicts(TOPIC);

        assertThat(run.path("kind").asString()).isEqualTo("CONFLICTS");
        JsonNode result = run.path("approaches");
        assertThat(result.path("relation").asString()).isEqualTo("CONFLICTING");
        assertThat(result.path("voices")).hasSize(2);
        assertThat(result.path("pairsJudged").asInt()).isEqualTo(1);
        assertThat(result.path("synthesis").asString()).isEqualTo("DONE");
        JsonNode items = result.path("items");
        assertThat(items).hasSize(1);
        JsonNode item = items.get(0);
        assertThat(item.path("concept").asString()).isEqualTo("event sourcing");
        assertThat(item.path("confidence").asDouble()).isGreaterThanOrEqualTo(0.6);
        assertThat(item.path("sides")).hasSize(2);
        assertThat(item.at("/sides/0/book/id").asString()).isEqualTo(duel.first().id().toString());
        assertThat(item.at("/sides/1/book/id").asString()).isEqualTo(duel.second().id().toString());
        for (JsonNode side : item.path("sides")) {
            assertThat(side.path("statement").asString()).isNotBlank();
            assertThat(side.path("position").asString()).contains("holds a position on event sourcing");
            assertThat(side.path("support").asString()).isEqualTo("SUPPORTED");
            assertThat(side.path("assumptions")).hasSize(1);
            assertThat(side.at("/assumptions/0/support").asString()).isEqualTo("SUPPORTED");
            assertThat(side.path("readerPath").asString()).contains("/read?page=");
            // every citation of a side is a passage of that side's own book
            assertThat(side.path("citations")).isNotEmpty();
            for (int i = 0; i < side.path("citations").size(); i++) {
                assertThat(citation(run, side, i).path("bookId").asString()).isEqualTo(side.at("/book/id").asString());
            }
            assertThat(run.path("citations").get(side.at("/assumptions/0/citations/0").asInt() - 1).path("bookId").asString())
                    .isEqualTo(side.at("/book/id").asString());
        }
        assertThat(result.path("rejected")).isEmpty();
        assertThat(run.path("promptVersions").has("knowledge/position-stance")).isTrue();
        assertThat(run.path("promptVersions").has("discovery/approaches")).isTrue();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM llm_call WHERE trace_id = ?::uuid AND purpose = ?",
                Integer.class, run.path("traceId").asString(), "DISCOVERY_CONFLICTS")).isPositive();
        // the run is stored and read back
        assertThat(getJson("/api/discovery/runs/" + run.path("id").asString()).at("/approaches/items")).hasSize(1);
    }

    @Test
    void aPairLabelledAgreeingIsNotPresentedAsAConflict() throws Exception {
        duel("Events are the record of what happened.", "AGREEING: events are the record of what happened.");

        JsonNode run = conflicts(TOPIC);

        assertThat(run.at("/approaches/items")).isEmpty();
        JsonNode rejected = run.at("/approaches/rejected");
        assertThat(rejected).hasSize(1);
        assertThat(rejected.get(0).path("stance").asString()).isEqualTo("agreeing");
        assertThat(rejected.get(0).path("reason").asString()).isEqualTo("OTHER_STANCE");
        assertThat(codes(run)).contains("NO_CONFLICTS");
        assertThat(run.at("/approaches/synthesis").asString()).isEqualTo("NONE");
        assertThat(run.path("promptVersions").has("discovery/approaches")).isFalse();
    }

    @Test
    void aPairTheDecisionIsNotSureOfIsNotAConflictEither() throws Exception {
        duel("Replaying events is the only honest record.", "UNSURE: keep the state in a table.");

        JsonNode run = conflicts(TOPIC);

        assertThat(run.at("/approaches/items")).isEmpty();
        assertThat(run.at("/approaches/rejected/0/reason").asString()).isEqualTo("NOT_SURE");
        assertThat(run.at("/approaches/rejected/0/stance").asString()).isEqualTo("conflicting");
    }

    @Test
    void aRefusedDecisionIsNotVerifiedAndNeverAConflict() throws Exception {
        duel("Replaying events is the only honest record.", "STANCEFAIL keep the state in a table.");

        JsonNode run = conflicts(TOPIC);

        assertThat(run.at("/approaches/items")).isEmpty();
        assertThat(run.at("/approaches/rejected/0/reason").asString()).isEqualTo("NOT_VERIFIED");
        assertThat(run.at("/approaches/rejected/0/stance").isNull()).isTrue();
    }

    @Test
    void booksOfOneAuthorHaveNothingToDisagreeAbout() throws Exception {
        duel("Same Author", "Same Author", "Replaying is honest.", "Replaying is a burden.");

        JsonNode run = conflicts(TOPIC);

        assertThat(run.at("/approaches/items")).isEmpty();
        assertThat(codes(run)).contains("NOT_ENOUGH_AUTHORS");
        assertThat(run.path("promptVersions").has("knowledge/position-stance")).isFalse();
    }

    @Test
    void aConceptOnlyOneAuthorSpeaksOfIsNotCompared() throws Exception {
        Book first = readyBook("Ledgers", "Alice Author", "Event sourcing stores every change as an event.");
        readyBook("Gardens", "Bob Writer", "Gardens need water and sunshine in the morning.");
        mention(concept("event sourcing"), first, 0, "EXPLAINS", "Replaying events is honest.");

        JsonNode run = conflicts(TOPIC);

        assertThat(run.at("/approaches/items")).isEmpty();
        assertThat(codes(run)).contains("NO_COMPARABLE_STATEMENTS");
    }

    @Test
    void aTopicNoConceptMatchesSaysSoInsteadOfInventingAConflict() throws Exception {
        duel("Replaying events is honest.", "Keeping a table is simpler.");

        JsonNode run = conflicts("watering gardens");

        assertThat(run.at("/approaches/items")).isEmpty();
        assertThat(codes(run)).contains("NO_CONCEPT_MATCH");
    }

    @Test
    void aPositionThePassageDoesNotSupportStaysVisibleAndMarked() throws Exception {
        duel("Replaying events is honest.", "Keeping a table is simpler.");

        JsonNode run = conflicts(TOPIC + " UNSUPPORTED");

        JsonNode sides = run.at("/approaches/items/0/sides");
        assertThat(sides.get(0).path("support").asString()).isEqualTo("UNSUPPORTED");
        assertThat(sides.get(0).path("position").asString()).contains("UNSUPPORTED");
        assertThat(sides.get(1).path("support").asString()).isEqualTo("SUPPORTED");
        assertThat(codes(run)).contains("STATEMENTS_NOT_SUPPORTED");
    }

    @Test
    void aLabelOfTheOtherAuthorsPassageIsNotAcceptedAsASupport() throws Exception {
        Duel duel = duel("Replaying events is honest.", "Keeping a table is simpler.");

        JsonNode run = conflicts(TOPIC + " FOREIGNLABEL");

        JsonNode first = run.at("/approaches/items/0/sides/0");
        // the position cited the other author's passage: it is dropped and the side keeps the author's recorded statement
        assertThat(first.path("position").isNull()).isTrue();
        assertThat(first.path("support").asString()).isEqualTo("NONE");
        assertThat(first.path("statement").asString()).isEqualTo("Replaying events is honest.");
        assertThat(first.at("/book/id").asString()).isEqualTo(duel.first().id().toString());
        run.path("citations").forEach(c -> assertThat(c.path("claim").asString()).doesNotContain("Alice Author holds"));
    }

    @Test
    void whenTheModelCannotBeAskedTheItemsCarryTheRecordedStatements() throws Exception {
        duel("Replaying events is honest.", "Keeping a table is simpler.");

        JsonNode run = conflicts(TOPIC + " GENFAIL");

        assertThat(run.at("/approaches/synthesis").asString()).isEqualTo("UNAVAILABLE");
        assertThat(run.at("/approaches/items")).hasSize(1);
        assertThat(run.at("/approaches/items/0/sides/0/position").isNull()).isTrue();
        assertThat(codes(run)).contains("SYNTHESIS_UNAVAILABLE");
    }

    @Test
    void aSelectedModelIsTheOneTheSynthesisIsAskedWith() throws Exception {
        duel("Replaying events is honest.", "Keeping a table is simpler.");

        JsonNode run = postJson("/api/discovery/conflicts", "{\"topic\": \"" + TOPIC + "\", \"model\":"
                + " {\"vendor\": \"anthropic\", \"model\": \"claude-haiku-5-5\"}}");

        assertThat(run.at("/approaches/items")).hasSize(1);
        assertThat(jdbc.queryForObject("SELECT model_requested FROM llm_call WHERE trace_id = ?::uuid AND prompt_id = ?",
                String.class, run.path("traceId").asString(), "discovery/approaches")).isEqualTo("claude-haiku-5-5");
        // without a selection the prompt file's model is used
        JsonNode plain = conflicts(TOPIC);
        assertThat(jdbc.queryForObject("SELECT model_requested FROM llm_call WHERE trace_id = ?::uuid AND prompt_id = ?",
                String.class, plain.path("traceId").asString(), "discovery/approaches")).isEqualTo("claude-sonnet-5-5");
    }

    @Test
    void moreStatementPairsThanTheDecisionTakesAreLimitedAndEveryAuthorIsStillCompared() throws Exception {
        java.util.List<String> names = java.util.List.of("Alice Author", "Bob Writer", "Carl Thinker", "Dora Scholar");
        java.util.UUID concept = concept("event sourcing");
        for (String name : names) {
            Book book = readyBook("Book of " + name.substring(0, 4), name, "Event sourcing as " + name + " sees it, first.",
                    "Event sourcing as " + name + " sees it, second.");
            mention(concept, book, 0, "EXPLAINS", name + " explains it.");
            mention(concept, book, 1, "APPLIES", name + " applies it.");
        }

        JsonNode run = conflicts(TOPIC);

        JsonNode result = run.path("approaches");
        assertThat(result.path("pairsFound").asInt()).isEqualTo(24); // 6 pairs of authors x 2 x 2 statements
        assertThat(result.path("pairsJudged").asInt()).isEqualTo(20);
        assertThat(codes(run)).contains("PAIRS_LIMITED");
        assertThat(result.path("items")).hasSize(20);
        java.util.Set<String> compared = new java.util.TreeSet<>();
        result.path("items").forEach(item -> item.path("sides").forEach(side -> compared.add(side.at("/voice/name").asString())));
        assertThat(compared).containsExactlyInAnyOrderElementsOf(names);
    }

    @Test
    void aCoAuthoredBookIsAVoiceOfItsOwnAndOneAuthorsBooksAreOneVoice() throws Exception {
        java.util.UUID concept = concept("event sourcing");
        Book solo = readyBook("Solo one", "Alice Author", "Event sourcing, first view of Alice.");
        Book soloToo = readyBook("Solo two", "Alice Author", "Event sourcing, second view of Alice.");
        Book together = readyBookBy("Together", java.util.List.of("Alice Author", "Bob Writer"),
                "Event sourcing, the view of Alice and Bob together.");
        mention(concept, solo, 0, "EXPLAINS", "Alice explains it in her first book.");
        mention(concept, soloToo, 0, "EXPLAINS", "Alice explains it in her second book.");
        mention(concept, together, 0, "CRITIQUES", "Alice and Bob criticise it together.");

        JsonNode run = conflicts(TOPIC);

        JsonNode voices = run.at("/approaches/voices");
        assertThat(voices).hasSize(2);
        assertThat(voices.get(0).path("name").asString()).isEqualTo("Alice Author");
        assertThat(voices.get(0).path("books")).hasSize(2);
        assertThat(voices.get(1).path("name").asString()).isEqualTo("Alice Author, Bob Writer");
        assertThat(voices.get(1).path("books")).hasSize(1);
        // the two books of one author are never set against each other: every pair has the co-authored voice on one side
        JsonNode items = run.at("/approaches/items");
        assertThat(items).isNotEmpty();
        for (JsonNode item : items) {
            assertThat(item.at("/sides/0/voice/name").asString()).isNotEqualTo(item.at("/sides/1/voice/name").asString());
        }
    }

    @Test
    void theInputIsChecked() throws Exception {
        assertThat(postStatus("/api/discovery/conflicts", "{\"topic\": \"  \"}")).isEqualTo(400);
        assertThat(postStatus("/api/discovery/conflicts", "{\"topic\": \"" + TOPIC + "\", \"model\":"
                + " {\"vendor\": \"nobody\", \"model\": \"nothing\"}}")).isEqualTo(400);
    }

    @Test
    void anEmptyLibraryHasNothingToCompare() throws Exception {
        JsonNode run = conflicts(TOPIC);

        assertThat(run.at("/approaches/items")).isEmpty();
        assertThat(codes(run)).contains("NO_READY_BOOKS");
    }
}
