package com.personallibrary.knowledge.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * EXTRACT_KNOWLEDGE and LINK_KNOWLEDGE on seeded books: what is read and written in both indexing modes (the decisions
 * stay online in BATCH mode), the cost bound of a long book, reuse by input hash, and a part the model cannot read.
 */
class KnowledgeExtractionIT extends AbstractKnowledgeIT {

    /** The cap of the long-book tests; the application default is {@link KnowledgeProperties#DEFAULT_MAX_PARTS}. */
    private static final int CAP = 40;

    @org.springframework.beans.factory.annotation.Autowired
    KnowledgeProperties properties;
    @org.springframework.beans.factory.annotation.Autowired
    ExtractKnowledgeStage extractStage;

    @org.junit.jupiter.api.BeforeEach
    void capParts() {
        properties.setMaxParts(CAP);
    }

    @org.junit.jupiter.api.AfterEach
    void restoreCap() {
        properties.setMaxParts(KnowledgeProperties.DEFAULT_MAX_PARTS);
    }

    /** Three chunks of 12,000 characters: each is a part of its own. */
    private com.personallibrary.retrieval.RetrievalLibrary.Sec threeParts(String second) {
        return chapter("Chapter", prose(12_000, "aggregates", "repositories"),
                prose(12_000, second, "factories"), prose(12_000, "services", "entities"));
    }

    @Test
    void readsThePartsAndWritesConceptsMentionsRelationsAndReferencesInSyncMode() throws Exception {
        String suffix = Long.toString(System.nanoTime());
        UUID book = book("Extraction Book " + suffix, null, chapter("Aggregates",
                prose(900, "aggregates", "repositories") + " We also see \"Domain Language Basics\" by Jane Roe (2004)."
                        + " ", prose(200, "factories")));

        engine.runUntilIdle();

        assertThat(stageStatus(book, "EXTRACT_KNOWLEDGE")).isEqualTo("DONE");
        assertThat(stageStatus(book, "LINK_KNOWLEDGE")).isEqualTo("DONE");
        assertThat(count("SELECT count(*) FROM knowledge_extraction WHERE book_id = ? AND status = 'DONE'", book))
                .isEqualTo(1);
        assertThat(knowledge.extractRequests.get()).isEqualTo(1);
        assertThat(jdbc.queryForList("SELECT c.name FROM concept c JOIN concept_mention m ON m.concept_id = c.id WHERE"
                + " m.book_id = ? ORDER BY c.name", String.class, book)).contains("Aggregates", "Repositories",
                        "Factories");
        // every mention is a chunk of the book, with the place of the chunk's own text and its PDF page
        assertThat(count("SELECT count(*) FROM concept_mention m LEFT JOIN chunk k ON k.id = m.chunk_id WHERE m.book_id"
                + " = ? AND (k.id IS NULL OR m.char_start <> k.core_start OR m.char_end <> k.char_end OR m.pdf_page <>"
                + " k.page_start)", book)).isZero();
        assertThat(count("SELECT count(*) FROM concept_mention WHERE book_id = ? AND kind = 'APPLIES'", book))
                .isPositive();
        assertThat(count("SELECT count(*) FROM concept_relation WHERE book_id = ? AND type = 'PREREQUISITE_OF'", book))
                .isEqualTo(1);
        assertThat(count("SELECT count(*) FROM work_reference WHERE citing_book_id = ? AND title = 'Domain Language"
                + " Basics'", book)).isEqualTo(1);
        assertThat(stageSummary(book, "LINK_KNOWLEDGE")).contains("concepts").contains("1 referenced works");
        assertThat(calls(book, "EXTRACT_KNOWLEDGE", "ONLINE")).isEqualTo(1);

        JsonNode view = json.readTree(mvc.perform(get("/api/books/" + book + "/knowledge")).andReturn().getResponse()
                .getContentAsString());
        assertThat(view.at("/counts/concepts").asInt()).isEqualTo(3);
        assertThat(view.at("/extraction/read").asInt()).isEqualTo(1);
        assertThat(view.at("/cost/byPurpose/EXTRACT_KNOWLEDGE").asInt()).isEqualTo(1);
        assertThat(view.at("/readiness/ready").asBoolean()).isTrue();
        assertThat(view.at("/concepts/0/example/readerPath").asString()).startsWith("/books/" + book + "/read?page=");
    }

    @Test
    void inBatchModeTheReadingIsOneBatchAndTheDecisionsStayOnline() throws Exception {
        String suffix = Long.toString(System.nanoTime());
        // a first book gives the library a concept; the batch book names a similar one that the decision is asked about
        book("First Book " + suffix, null, chapter("Builders", prose(900, "builders")));
        engine.runUntilIdle();
        knowledge.sameAs.put("constructors", "Builders");
        UUID second = book("Batch Book " + suffix, "BATCH", chapter("Constructors", prose(900, "constructors")));

        for (int i = 0; i < 12 && !"DONE".equals(stageStatus(second, "OVERLAP")); i++) {
            turn();
        }

        assertThat(stageStatus(second, "EXTRACT_KNOWLEDGE")).isEqualTo("DONE");
        assertThat(stageStatus(second, "LINK_KNOWLEDGE")).isEqualTo("DONE");
        assertThat(calls(second, "EXTRACT_KNOWLEDGE", "BATCH")).isEqualTo(1);
        assertThat(calls(second, "EXTRACT_KNOWLEDGE", "ONLINE")).as("no online call for batchable work").isZero();
        assertThat(decisionCalls(second, "knowledge/merge-concepts")).as("decisions are online in BATCH mode")
                .isPositive();
        assertThat(count("SELECT count(*) FROM concept_mention m JOIN concept c ON c.id = m.concept_id WHERE m.book_id"
                + " = ? AND c.name = 'Builders'", second)).isPositive();
    }

    @Test
    void aLongBookIsReadAtPartsSpreadOverItAndTheRestIsRecordedAsSkipped() throws Exception {
        String[] chunks = new String[CAP + 5];
        for (int i = 0; i < chunks.length; i++) {
            chunks[i] = prose(12_000, "aggregates") + " Part number " + i + ".";
        }
        UUID book = book("Long Book " + System.nanoTime(), null, chapter("Everything", chunks));

        engine.runUntilIdle();

        assertThat(stageStatus(book, "EXTRACT_KNOWLEDGE")).isEqualTo("DONE");
        assertThat(knowledge.extractRequests.get()).isEqualTo(CAP);
        assertThat(count("SELECT count(*) FROM knowledge_extraction WHERE book_id = ? AND status = 'SKIPPED'", book))
                .isEqualTo(5);
        assertThat(count("SELECT count(*) FROM knowledge_extraction WHERE book_id = ? AND status = 'DONE'", book))
                .isEqualTo(CAP);
        assertThat(stageSummary(book, "EXTRACT_KNOWLEDGE")).contains("5 parts skipped");
        List<Integer> read = jdbc.queryForList("SELECT ordinal FROM knowledge_extraction WHERE book_id = ? AND status ="
                + " 'DONE' ORDER BY ordinal", Integer.class, book);
        assertThat(read.get(0)).as("the first part is read").isZero();
        assertThat(read.get(read.size() - 1)).as("the last part is read").isEqualTo(chunks.length - 1);
        JsonNode view = json.readTree(mvc.perform(get("/api/books/" + book + "/knowledge")).andReturn().getResponse()
                .getContentAsString());
        assertThat(view.at("/extraction/skipped").asInt()).isEqualTo(5);
        assertThat(view.at("/extraction/unread/0/reason").asString()).contains("spread evenly");
        // the book is ready for discovery on the parts that were read, and says that the others were not
        assertThat(view.at("/readiness/ready").asBoolean()).isTrue();
        assertThat(view.at("/readiness/partial").asBoolean()).isTrue();
        assertThat(view.at("/readiness/skipped").asInt()).isEqualTo(5);
        assertThat(view.at("/readiness/parts").asInt()).isEqualTo(chunks.length);
        assertThat(view.at("/readiness/gaps").asInt()).isZero();
        JsonNode detail = json.readTree(mvc.perform(get("/api/books/" + book)).andReturn().getResponse()
                .getContentAsString());
        assertThat(detail.at("/discoverySkipped").asInt()).isEqualTo(5);
        assertThat(detail.at("/discoveryParts").asInt()).isEqualTo(chunks.length);
        assertThat(detail.at("/discoveryGaps").asInt()).isZero();
    }

    @Test
    void raisingTheLimitReadsOnlyThePartsThatWereNotReadBefore() throws Exception {
        String[] chunks = new String[CAP + 5];
        for (int i = 0; i < chunks.length; i++) {
            chunks[i] = prose(12_000, "aggregates") + " Part number " + i + ".";
        }
        UUID book = book("Raised Book " + System.nanoTime(), null, chapter("Everything", chunks));
        engine.runUntilIdle();
        assertThat(knowledge.extractRequests.get()).isEqualTo(CAP);
        assertThat(extractStage.outdated(new com.personallibrary.shared.BookId(book))).as("same limit").isFalse();
        knowledge.reset();

        properties.setMaxParts(KnowledgeProperties.DEFAULT_MAX_PARTS);
        assertThat(extractStage.outdated(new com.personallibrary.shared.BookId(book))).isTrue();
        start(book);
        engine.runUntilIdle();

        assertThat(knowledge.extractRequests.get()).as("only the five parts that had no answer").isEqualTo(5);
        assertThat(count("SELECT count(*) FROM knowledge_extraction WHERE book_id = ? AND status = 'DONE'", book))
                .isEqualTo(CAP + 5);
        assertThat(count("SELECT count(*) FROM knowledge_extraction WHERE book_id = ? AND status = 'SKIPPED'", book))
                .isZero();
        assertThat(stageSummary(book, "EXTRACT_KNOWLEDGE")).contains("45 of 45 parts read").contains("5 model calls")
                .doesNotContain("skipped");
        assertThat(extractStage.outdated(new com.personallibrary.shared.BookId(book))).isFalse();
        JsonNode view = json.readTree(mvc.perform(get("/api/books/" + book + "/knowledge")).andReturn().getResponse()
                .getContentAsString());
        assertThat(view.at("/readiness/partial").asBoolean()).isFalse();
        assertThat(view.at("/readiness/skipped").asInt()).isZero();
    }

    @Test
    void aRunThatRepeatsAsksNoModelAndAChangedPartAsksAgainForItselfOnly() throws Exception {
        UUID book = book("Reuse Book " + System.nanoTime(), null, threeParts("builders"));
        engine.runUntilIdle();
        assertThat(knowledge.extractRequests.get()).isEqualTo(3);
        knowledge.reset();

        start(book);
        engine.runUntilIdle();

        assertThat(stageStatus(book, "EXTRACT_KNOWLEDGE")).isEqualTo("DONE");
        assertThat(knowledge.extractRequests.get()).isZero();
        assertThat(stageSummary(book, "EXTRACT_KNOWLEDGE")).contains("no model call");
        assertThat(stageSummary(book, "LINK_KNOWLEDGE")).contains("no model call");

        // the text is cut again (new chunk ids, a new generation) with one part changed
        seed(book, 2, threeParts("changed"));
        start(book);
        engine.runUntilIdle();

        assertThat(knowledge.extractRequests.get()).as("only the changed part").isEqualTo(1);
        assertThat(count("SELECT count(*) FROM knowledge_extraction WHERE book_id = ? AND text_generation = 2 AND status"
                + " = 'DONE'", book)).isEqualTo(3);
        assertThat(count("SELECT count(*) FROM concept_mention WHERE book_id = ? AND text_generation = 2", book))
                .isPositive();
        assertThat(count("SELECT count(*) FROM concept_mention WHERE book_id = ? AND text_generation <> 2", book))
                .isZero();
    }

    @Test
    void aPartTheModelCannotReadIsAGapTheStageStillFinishesAndARetryFillsOnlyTheGap() throws Exception {
        UUID book = book("Gap Book " + System.nanoTime(), null, chapter("Gappy chapter",
                prose(12_000, "aggregates"), prose(12_000, "repositories")));
        knowledge.invalidFor = "Gappy chapter";

        engine.runUntilIdle();

        assertThat(stageStatus(book, "EXTRACT_KNOWLEDGE")).as("a gap does not fail the stage").isEqualTo("DONE");
        assertThat(count("SELECT count(*) FROM knowledge_extraction WHERE book_id = ? AND status = 'GAP'", book))
                .isEqualTo(2);
        assertThat(knowledge.extractRequests.get()).as("two attempts for each part").isEqualTo(4);
        assertThat(stageSummary(book, "EXTRACT_KNOWLEDGE")).contains("2 parts could not be read");
        assertThat(stageStatus(book, "LINK_KNOWLEDGE")).isEqualTo("DONE");
        assertThat(count("SELECT attempts FROM knowledge_extraction WHERE book_id = ? ORDER BY ordinal LIMIT 1", book))
                .as("attempts start again in the next run").isZero();
        JsonNode view = json.readTree(mvc.perform(get("/api/books/" + book + "/knowledge")).andReturn().getResponse()
                .getContentAsString());
        assertThat(view.at("/extraction/gaps").asInt()).isEqualTo(2);
        assertThat(view.at("/extraction/unread/0/status").asString()).isEqualTo("GAP");

        knowledge.reset();
        start(book);
        engine.runUntilIdle();

        assertThat(knowledge.extractRequests.get()).as("the gaps only").isEqualTo(2);
        assertThat(count("SELECT count(*) FROM knowledge_extraction WHERE book_id = ? AND status = 'GAP'", book))
                .isZero();
        assertThat(stageSummary(book, "EXTRACT_KNOWLEDGE")).doesNotContain("could not be read");
    }

    @Test
    void aBookWithoutTextOfItsOwnIsSkippedWithTheReason() throws Exception {
        UUID book = book("Matter Book " + System.nanoTime(), null,
                com.personallibrary.retrieval.RetrievalLibrary.sec("Index", com.personallibrary.processing.SectionTree.Kind
                        .INDEX, -1, "aggregates, 3"));

        engine.runUntilIdle();

        assertThat(stageStatus(book, "EXTRACT_KNOWLEDGE")).isEqualTo("SKIPPED");
        assertThat(stageSummary(book, "EXTRACT_KNOWLEDGE")).contains("no text of its own");
    }
}
