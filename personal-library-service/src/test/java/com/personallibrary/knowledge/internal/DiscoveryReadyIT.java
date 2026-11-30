package com.personallibrary.knowledge.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import java.util.UUID;

import com.personallibrary.knowledge.KnowledgeGraph;
import com.personallibrary.shared.BookId;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;

/**
 * A book is ready for discovery when its OVERLAP stage is done on the text it has now, and not before; the readiness is
 * on the book, on the catalog card and in the knowledge view, and goes with the readiness for questions.
 */
class DiscoveryReadyIT extends AbstractKnowledgeIT {

    @Autowired
    KnowledgeGraph graph;

    private JsonNode detail(UUID book) throws Exception {
        return json.readTree(mvc.perform(get("/api/books/" + book)).andReturn().getResponse().getContentAsString());
    }

    private JsonNode card(UUID book) throws Exception {
        JsonNode page = json.readTree(mvc.perform(get("/api/books?limit=200")).andReturn().getResponse()
                .getContentAsString());
        for (JsonNode item : page.at("/items")) {
            if (item.at("/id").asString().equals(book.toString())) {
                return item;
            }
        }
        throw new AssertionError("The book is not in the catalog");
    }

    @Test
    void aBookIsReadyOnceTheOverlapStageIsDoneAndOnlyForTheTextItHas() throws Exception {
        UUID book = book("Ready Book " + System.nanoTime(), null, chapter("Soil", prose(900, "gardening")));
        BookId id = new BookId(book);
        assertThat(graph.discoveryReady(id)).isFalse();
        assertThat(detail(book).at("/discoveryReadyAt").isNull()).isTrue();

        engine.runUntilIdle();

        assertThat(stageStatus(book, "OVERLAP")).isEqualTo("DONE");
        assertThat(graph.discoveryReady(id)).isTrue();
        assertThat(graph.discoveryReadyBooks()).contains(book);
        assertThat(detail(book).at("/discoveryReadyAt").asString()).isNotBlank();
        assertThat(card(book).at("/discoveryReadyAt").asString()).isNotBlank();
        JsonNode view = json.readTree(mvc.perform(get("/api/books/" + book + "/knowledge")).andReturn().getResponse()
                .getContentAsString());
        assertThat(view.at("/readiness/ready").asBoolean()).isTrue();
        assertThat(view.at("/readiness/textGeneration").asInt()).isEqualTo(1);

        // the text is cut again: what was computed on the old one is not "ready" any more
        seed(book, 2, chapter("Soil", prose(900, "gardening")));
        assertThat(graph.discoveryReady(id)).isFalse();
        assertThat(graph.discoveryReadyBooks()).doesNotContain(book);

        start(book);
        engine.runUntilIdle();
        assertThat(graph.discoveryReady(id)).isTrue();
        assertThat(graph.readiness(id).textGeneration()).isEqualTo(2);
    }

    @Test
    void aBookThatCannotBeAskedQuestionsAnyMoreIsNotReadyForDiscovery() throws Exception {
        UUID book = book("Unready Book " + System.nanoTime(), null, chapter("Soil", prose(900, "gardening")));
        engine.runUntilIdle();
        assertThat(graph.discoveryReady(new BookId(book))).isTrue();

        progress.setQuestionReadiness(new BookId(book), null, null);

        assertThat(count("SELECT count(*) FROM book_discovery_readiness WHERE book_id = ?", book)).isZero();
        assertThat(card(book).at("/discoveryReadyAt").isNull()).isTrue();
        assertThat(detail(book).at("/discoveryReadyAt").isNull()).isTrue();
    }

    @Test
    void aBookWhoseReadingIsStillWaitingForTheModelIsNotReady() throws Exception {
        UUID book = book("Waiting Book " + System.nanoTime(), null, chapter("Soil", prose(900, "gardening")));
        knowledge.fail = true;

        engine.runUntilIdle();

        assertThat(stageStatus(book, "EXTRACT_KNOWLEDGE")).isNotEqualTo("DONE");
        assertThat(stageStatus(book, "OVERLAP")).isNotEqualTo("DONE");
        assertThat(graph.discoveryReady(new BookId(book))).isFalse();
        assertThat(card(book).at("/discoveryReadyAt").isNull()).isTrue();
    }

    @Test
    void aBookWithoutTextOfItsOwnIsNotReadyAndSaysSo() throws Exception {
        UUID book = book("Matter Only " + System.nanoTime(), null, com.personallibrary.retrieval.RetrievalLibrary.sec(
                "Index", com.personallibrary.processing.SectionTree.Kind.INDEX, -1, "aggregates, 3"));

        engine.runUntilIdle();

        assertThat(stageStatus(book, "OVERLAP")).isEqualTo("SKIPPED");
        assertThat(graph.discoveryReady(new BookId(book))).isFalse();
    }
}
