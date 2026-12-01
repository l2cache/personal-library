package com.personallibrary.discovery;

import java.util.UUID;

import tools.jackson.databind.JsonNode;

/** Two authors who speak of one concept, for the tests of alternatives and conflicts. */
abstract class AbstractApproachesIT extends AbstractDiscoveryIT {

    static final String TOPIC = "event sourcing";

    /** The two books and the concept they share; the statements are what the graph records the authors as stating. */
    record Duel(Book first, Book second, UUID concept) {
    }

    Duel duel(String firstStatement, String secondStatement) throws Exception {
        return duel("Alice Author", "Bob Writer", firstStatement, secondStatement);
    }

    Duel duel(String firstAuthor, String secondAuthor, String firstStatement, String secondStatement) throws Exception {
        Book first = readyBook("Ledgers", firstAuthor,
                "Event sourcing stores every change as an event and rebuilds the state by replaying them.");
        Book second = readyBook("Snapshots", secondAuthor,
                "Event sourcing is a burden: keep the current state in a table and skip the replay of events.");
        UUID concept = concept("event sourcing");
        mention(concept, first, 0, "EXPLAINS", firstStatement);
        mention(concept, second, 0, "CRITIQUES", secondStatement);
        return new Duel(first, second, concept);
    }

    JsonNode conflicts(String topic) throws Exception {
        return postJson("/api/discovery/conflicts", "{\"topic\": \"" + topic + "\"}");
    }

    JsonNode alternatives(String topic) throws Exception {
        return postJson("/api/discovery/alternatives", "{\"topic\": \"" + topic + "\"}");
    }

    /** The citation a side's position cites: the run's citation with that ordinal. */
    static JsonNode citation(JsonNode run, JsonNode side, int index) {
        return run.path("citations").get(side.path("citations").get(index).asInt() - 1);
    }
}
