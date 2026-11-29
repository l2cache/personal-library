package com.personallibrary.conversation;

import static com.personallibrary.retrieval.RetrievalLibrary.sec;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Set;
import java.util.UUID;

import com.personallibrary.AbstractIntegrationTest;
import com.personallibrary.catalog.ExcerptPolicy;
import com.personallibrary.catalog.IndexingProgress;
import com.personallibrary.conversation.ConversationFixture.Asked;
import com.personallibrary.conversation.internal.AnswerComposer;
import com.personallibrary.conversation.internal.ParsedAnswer;
import com.personallibrary.model.EmbeddingGateway;
import com.personallibrary.processing.EmbeddingSpaces;
import com.personallibrary.processing.SectionTree.Kind;
import com.personallibrary.retrieval.FoundPassage;
import com.personallibrary.retrieval.PassageRetriever;
import com.personallibrary.retrieval.RetrievalSettings;
import com.personallibrary.retrieval.SourceScope;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * A citation is a snapshot: printed page and PDF page of an offset book, the part of a passage that supports the claim
 * with its own page, what the book's excerpt policy allows, gaps stated and not invented, and nothing lost when the
 * book is processed again.
 */
@AutoConfigureMockMvc
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class CitationSnapshotIT extends AbstractIntegrationTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper json;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    EmbeddingGateway embeddings;
    @Autowired
    EmbeddingSpaces spaces;
    @Autowired
    IndexingProgress progress;
    @Autowired
    ConversationService conversations;
    @Autowired
    AnswerService answers;
    @Autowired
    PassageRetriever retriever;
    @Autowired
    AnswerComposer composer;
    @Autowired
    com.personallibrary.conversation.internal.ConversationStore store;

    ConversationFixture fixture;
    String u = String.valueOf(System.nanoTime());
    UUID offset;
    UUID twoPages;
    UUID bare;
    UUID longBook;
    UUID outlive;

    static final String FIRST = "Gardens need regular water and some shade in the long summer.";
    static final String SECOND = "Quokkas hop across mudflats near lighthouses.";
    static final String QUESTION = "How does the aggregate root guard the consistency boundary?";

    @BeforeAll
    void seed() throws Exception {
        fixture = new ConversationFixture(mvc, json, jdbc, embeddings, spaces, progress, conversations, answers);

        offset = fixture.library.upload("Offset Book " + u, List.of("Alice Author"), List.of());
        fixture.library.patchBook(offset, "{\"edition\":\"Second edition\"}");
        fixture.seeder.seed(offset, 1, false, true, List.of(sec("Aggregates", Kind.CHAPTER, -1,
                "The aggregate root guards the consistency boundary of the aggregate.")));
        // the printed page 23 is PDF page 41 in this book
        jdbc.update("UPDATE chunk SET page_start = 41, page_end = 41, label_start = '23', label_end = '23' WHERE book_id = ?",
                offset);

        twoPages = fixture.library.upload("Two Pages " + u, List.of("Bob Writer"), List.of());
        fixture.seeder.seed(twoPages, 1, false, true, List.of(sec("Mixed", Kind.CHAPTER, -1, FIRST + " " + SECOND)));
        jdbc.update("UPDATE chunk SET page_start = 41, page_end = 42, label_start = '23', label_end = '24' WHERE book_id = ?",
                twoPages);
        int split = FIRST.length() + 1;
        int end = (FIRST + " " + SECOND).length();
        jdbc.update("""
                INSERT INTO book_page (book_id, generation, page_no, printed_label, label_source, text, char_start, char_end)
                VALUES (?, 1, 41, '23', 'PDF_PAGE_LABELS', ?, 0, ?), (?, 1, 42, '24', 'PDF_PAGE_LABELS', ?, ?, ?)""",
                twoPages, FIRST, split, twoPages, SECOND, split, end);

        bare = fixture.library.upload("Bare Book " + u, List.of(), List.of());
        fixture.seeder.seed(bare, 1, false, false, List.of(sec("Loose", Kind.FRONT_MATTER, -1,
                "The aggregate root guards the consistency boundary of the aggregate.")));

        outlive = fixture.library.upload("Outlive Book " + u, List.of("Dora Dee"), List.of());
        fixture.seeder.seed(outlive, 1, false, true, List.of(sec("Aggregates", Kind.CHAPTER, -1,
                "The aggregate root guards the consistency boundary of the aggregate.")));
        jdbc.update("UPDATE chunk SET page_start = 41, page_end = 41, label_start = '23', label_end = '23' WHERE book_id = ?",
                outlive);

        longBook = fixture.library.upload("Long Book " + u, List.of("Carol Cook"), List.of());
        fixture.seeder.seed(longBook, 1, false, true, List.of(sec("Long", Kind.CHAPTER, -1,
                ("The aggregate root guards the consistency boundary of the aggregate and everything else ").repeat(12)
                        + "end.")));
    }

    private Asked ask(UUID book) {
        return fixture.ask(fixture.conversation(ConversationFixture.settings(new SourceScope.OneBook(book),
                GroundingMode.STRICT_LIBRARY)).id(), QUESTION);
    }

    private JsonNode citation(UUID id) throws Exception {
        return fixture.library.get("/api/citations/" + id);
    }

    @Test
    void thePrintedPageAndThePdfPageOfAnOffsetBookAreBothKept() throws Exception {
        Asked asked = ask(offset);

        Citation citation = asked.done().citations().get(0);
        assertThat(citation.printedPage()).isEqualTo("23");
        assertThat(citation.pdfPage()).isEqualTo(41);
        assertThat(citation.pdfPageEnd()).isEqualTo(41);
        assertThat(citation.edition()).isEqualTo("Second edition");
        assertThat(citation.gaps()).isEmpty();
        assertThat(citation.readerPath()).startsWith("/books/" + offset + "/read?page=41&citation=" + citation.id());
        JsonNode read = citation(citation.id());
        assertThat(read.get("printedPage").asText()).isEqualTo("23");
        assertThat(read.get("pdfPage").asInt()).isEqualTo(41);
        assertThat(read.get("readerPath").asText()).isEqualTo(citation.readerPath());
    }

    @Test
    void theCitationOfAClaimIsNarrowedToTheSentenceAndThePageThatHoldsIt() {
        FoundPassage passage = retriever.retrieve(new PassageRetriever.Request("quokkas mudflats lighthouses",
                new SourceScope.OneBook(twoPages), RetrievalSettings.fromJson("{\"neighbours\":0}"))).passages().get(0);
        assertThat(passage.pdfPageStart()).isEqualTo(41);
        assertThat(passage.pdfPageEnd()).isEqualTo(42);
        var passages = composer.byLabel(composer.label(List.of(passage)));
        UUID message = UUID.randomUUID();

        ParsedAnswer second = composer.parse("Quokkas hop across the mudflats near lighthouses [P1].", Set.of("P1"),
                GroundingMode.STRICT_LIBRARY);
        Citation onSecond = composer.citations(message, second, passages, java.util.Map.of(twoPages, ExcerptPolicy.FULL))
                .get(0);
        ParsedAnswer first = composer.parse("Gardens need regular water and shade during the summer [P1].", Set.of("P1"),
                GroundingMode.STRICT_LIBRARY);
        Citation onFirst = composer.citations(message, first, passages, java.util.Map.of(twoPages, ExcerptPolicy.FULL))
                .get(0);

        assertThat(onSecond.excerpt()).isEqualTo(SECOND);
        assertThat(onSecond.pdfPage()).isEqualTo(42);
        assertThat(onSecond.printedPage()).isEqualTo("24");
        assertThat(onSecond.charStart()).isEqualTo(passage.coreStart() + FIRST.length() + 1);
        assertThat(onSecond.charEnd()).isEqualTo(passage.coreStart() + (FIRST + " " + SECOND).length());
        assertThat(onSecond.textGeneration()).isEqualTo(1L);
        assertThat(onFirst.excerpt()).isEqualTo(FIRST);
        assertThat(onFirst.pdfPage()).isEqualTo(41);
        assertThat(onFirst.printedPage()).isEqualTo("23");
        assertThat(onFirst.charStart()).isEqualTo(passage.coreStart());
        assertThat(onSecond.claim()).startsWith("Quokkas hop");
    }

    @Test
    void whatTheBookCannotSayIsStatedAsAGapNotInvented() {
        Asked asked = ask(bare);

        Citation citation = asked.done().citations().get(0);
        assertThat(citation.printedPage()).isNull();
        assertThat(citation.edition()).isNull();
        assertThat(citation.chapterTitle()).isNull();
        assertThat(citation.pdfPage()).isPositive();
        assertThat(citation.gaps()).contains(CitationGap.NO_PRINTED_PAGE, CitationGap.NO_EDITION,
                CitationGap.NO_CHAPTER);
    }

    @Test
    void theExcerptFollowsTheExcerptPolicyOfTheBook() throws Exception {
        Citation shortExcerpt = ask(longBook).done().citations().get(0);
        assertThat(shortExcerpt.excerpt()).endsWith("…");
        assertThat(shortExcerpt.excerpt().codePointCount(0, shortExcerpt.excerpt().length()))
                .isBetween(ExcerptPolicy.SHORT_LIMIT / 2, ExcerptPolicy.SHORT_LIMIT + 1);
        assertThat(shortExcerpt.gaps()).doesNotContain(CitationGap.EXCERPT_NOT_PERMITTED);

        setPolicy(longBook, "FULL");
        Citation full = ask(longBook).done().citations().get(0);
        assertThat(full.excerpt()).hasSizeGreaterThan(ExcerptPolicy.SHORT_LIMIT).endsWith("end.");

        setPolicy(longBook, "NONE");
        Citation none = ask(longBook).done().citations().get(0);
        assertThat(none.excerpt()).isNull();
        assertThat(none.gaps()).contains(CitationGap.EXCERPT_NOT_PERMITTED);
        // the place of the passage is still there: only the quotation is withheld
        assertThat(none.pdfPage()).isPositive();
        assertThat(none.charStart()).isNotNull();

        assertThat(fixture.library.get("/api/books/" + longBook + "/excerpt-policy").get("policy").asText())
                .isEqualTo("NONE");
        mvc.perform(put("/api/books/" + UUID.randomUUID() + "/excerpt-policy").contentType(MediaType.APPLICATION_JSON)
                .content("{\"policy\":\"FULL\"}")).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("BOOK_NOT_FOUND"));
        mvc.perform(put("/api/books/" + longBook + "/excerpt-policy").contentType(MediaType.APPLICATION_JSON)
                .content("{}")).andExpect(status().isBadRequest());
    }

    @Test
    void aCitationOutlivesTheChunkTheBookAndTheCache() throws Exception {
        Asked asked = ask(outlive);
        Citation made = asked.done().citations().get(0);
        UUID answer = asked.answer().id();

        // the book is processed again (its chunks are replaced), renamed, and the cache is gone
        jdbc.update("DELETE FROM chunk WHERE book_id = ?", outlive);
        fixture.library.patchBook(outlive, "{\"title\":\"Renamed " + u + "\"}");

        JsonNode read = citation(made.id());
        assertThat(read.get("title").asText()).isEqualTo("Outlive Book " + u);
        assertThat(read.get("chunkId").isNull()).isTrue();
        assertThat(read.get("printedPage").asText()).isEqualTo("23");
        assertThat(read.get("pdfPage").asInt()).isEqualTo(41);
        assertThat(read.get("excerpt").asText()).isEqualTo(made.excerpt());
        assertThat(read.get("readerPath").asText()).isEqualTo(made.readerPath());
        // the passages the model was given are kept too
        assertThat(jdbc.queryForObject("SELECT count(*) FROM message_passage WHERE message_id = ?", Integer.class,
                answer)).isPositive();
        // a citation is only ids and numbers: nothing in it names a file or the cache
        assertThat(read.toString()).doesNotContain("cache").doesNotContain(".pdf");
    }

    @Test
    void theMarkerPositionIsWhereTheMarkerStandsInTheStoredText() throws Exception {
        Asked asked = fixture.ask(fixture.conversation(ConversationFixture.settings(new SourceScope.OneBook(offset),
                GroundingMode.LIBRARY_FIRST, null, null, false)).id(), QUESTION + " MARKERS");

        String content = asked.answer().content();
        assertThat(content).doesNotContain("P99");
        assertThat(asked.done().citations()).hasSizeGreaterThanOrEqualTo(2);
        for (Citation citation : asked.done().citations()) {
            assertThat(content.startsWith("[" + citation.label() + "]", citation.markerStart()))
                    .as("marker %d (%s) at %d", citation.ordinal(), citation.label(), citation.markerStart()).isTrue();
        }
        // in order, and each marker is a different place
        assertThat(asked.done().citations()).extracting(Citation::markerStart).isSorted().doesNotHaveDuplicates();
        // the same positions come back from the stored conversation and from the single citation
        var stored = conversations.detail(asked.answer().conversationId()).messages().stream()
                .filter(m -> m.message().id().equals(asked.answer().id())).findFirst().orElseThrow().citations();
        assertThat(stored).extracting(Citation::markerStart)
                .containsExactlyElementsOf(asked.done().citations().stream().map(Citation::markerStart).toList());
        JsonNode read = citation(asked.done().citations().get(0).id());
        assertThat(read.get("markerStart").asInt()).isEqualTo(asked.done().citations().get(0).markerStart());
        assertThat(read.has("anchor")).isFalse();
    }

    @Test
    void theAnchorKeepsTheSpanForFindingItAgainWhateverTheExcerptPolicy() throws Exception {
        setPolicy(longBook, "NONE");

        Citation none = ask(longBook).done().citations().get(0);

        assertThat(none.excerpt()).isNull();
        var anchor = store.anchor(none.id()).orElseThrow();
        assertThat(anchor.text()).startsWith("The aggregate root guards the consistency boundary");
        assertThat(anchor.sha256()).isEqualTo(java.util.HexFormat.of().formatHex(java.security.MessageDigest
                .getInstance("SHA-256").digest(anchor.text().getBytes(java.nio.charset.StandardCharsets.UTF_8))));
        // the span and what stands around it are, in this order, in the text of the passage the model was given
        String passage = jdbc.queryForObject("""
                SELECT passage->>'text' FROM message_passage WHERE message_id = ? AND label = ?""", String.class,
                none.messageId(), none.label());
        assertThat(passage).contains(anchor.before() + anchor.text() + anchor.after());
        assertThat(anchor.text().length()).isEqualTo((int) (none.charEnd() - none.charStart()));
        // never sent
        assertThat(citation(none.id()).toString()).doesNotContain(anchor.sha256());
    }

    private void setPolicy(UUID book, String policy) throws Exception {
        fixture.library.put("/api/books/" + book + "/excerpt-policy", "{\"policy\":\"" + policy + "\"}", 200);
    }
}
