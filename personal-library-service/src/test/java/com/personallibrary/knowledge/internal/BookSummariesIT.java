package com.personallibrary.knowledge.internal;

import static com.personallibrary.retrieval.RetrievalLibrary.sec;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import com.personallibrary.processing.EmbeddingSpaces;
import com.personallibrary.processing.SectionTree.Kind;
import com.personallibrary.retrieval.RetrievalLibrary;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;

/**
 * {@code GET /api/books/{id}/summaries} and its branch endpoint on a book the stage summarised: the tree in reading order
 * with a part, a chapter with leaves and a folded small leaf, a sampled summary, a gap, the stage's states, a row of an
 * old tree and the size of the answer on a large book.
 */
class BookSummariesIT extends AbstractClassifyIT {

    @Autowired
    SummaryStubs.Controls summaryControls;
    @Autowired
    com.personallibrary.model.EmbeddingGateway embeddings;
    @Autowired
    EmbeddingSpaces spaces;
    @Autowired
    com.personallibrary.catalog.IndexingProgress progress;

    @AfterEach
    void resetSummaryStubs() {
        summaryControls.reset();
    }

    private static String text(String tag) {
        StringBuilder text = new StringBuilder();
        for (int i = 0; text.length() < 2100; i++) {
            text.append("The ").append(tag).append(" paragraph number ").append(i)
                    .append(" explains one idea of the section in plain words. ");
        }
        return text.toString();
    }

    private RetrievalLibrary Library() {
        return new RetrievalLibrary(jdbc, embeddings, spaces, progress);
    }

    /** A part, a chapter with two leaves and a small one, and a second chapter that is a leaf itself. */
    private RetrievalLibrary.Seeded seed(UUID book, long generation) {
        RetrievalLibrary.Seeded seeded = Library().seed(book, generation, false, true, List.of(
                sec("The Part", Kind.PART, -1),
                sec("Chapter A", Kind.CHAPTER, 0),
                sec("Alpha", Kind.SECTION, 1, text("alpha")),
                sec("Beta", Kind.SECTION, 1, text("beta")),
                sec("Tiny", Kind.SECTION, 1, "Short."),
                sec("Chapter B", Kind.CHAPTER, 0, text("chapter b"))));
        jdbc.update("UPDATE chunk SET text_hash = md5(text) WHERE book_id = ?", book);
        return seeded;
    }

    private void summarise(UUID book) {
        jdbc.update("UPDATE processing_job SET status = 'PENDING', run_after = now(), attempts = 0 WHERE book_id = ? "
                + "AND stage = 'SUMMARIZE'", book);
        engine.runUntilIdle();
    }

    private JsonNode overview(UUID book) throws Exception {
        return json.readTree(mvc.perform(get("/api/books/" + book + "/summaries")).andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString());
    }

    private JsonNode node(JsonNode overview, String title) {
        for (JsonNode n : overview.get("nodes")) {
            if (n.get("title").asString().equals(title)) {
                return n;
            }
        }
        throw new AssertionError("No node " + title + " in " + overview);
    }

    @Test
    void theTreeShowsEverySectionWithItsSummaryOrWhyItHasNone() throws Exception {
        UUID book = upload("Summaries " + System.nanoTime(), null);
        RetrievalLibrary.Seeded seeded = seed(book, 1);
        summarise(book);

        JsonNode o = overview(book);

        assertThat(o.get("state").asString()).isEqualTo("DONE");
        assertThat(o.get("detail").asString()).contains("model calls");
        assertThat(o.get("book").get("level").asString()).isEqualTo("BOOK");
        assertThat(o.get("book").get("text").asString()).isNotBlank();
        assertThat(o.get("book").get("supports")).isNotEmpty();
        assertThat(o.get("book").get("supports").get(0).get("readerPath").asString())
                .startsWith("/books/" + book + "/read?page=").contains("&hl=").contains("&gen=1");
        List<String> titles = new ArrayList<>();
        o.get("nodes").forEach(n -> titles.add(n.get("title").asString()));
        assertThat(titles).as("reading order").containsExactly("The Part", "Chapter A", "Alpha", "Beta", "Tiny",
                "Chapter B");
        assertThat(node(o, "The Part").get("coverage").asString()).isEqualTo("PART");
        assertThat(node(o, "Chapter A").get("coverage").asString()).isEqualTo("SUMMARIZED");
        assertThat(node(o, "Chapter A").get("summaryLevel").asString()).isEqualTo("CHAPTER");
        assertThat(node(o, "Chapter A").get("parentId").asString()).isEqualTo(seeded.sectionIds().get(0).toString());
        assertThat(node(o, "Alpha").get("depth").asInt()).isEqualTo(2);
        assertThat(node(o, "Alpha").get("coverage").asString()).isEqualTo("SUMMARIZED");
        assertThat(node(o, "Alpha").get("summaryLevel").asString()).isEqualTo("LEAF");
        assertThat(node(o, "Alpha").get("words").asInt()).isPositive();
        assertThat(node(o, "Alpha").get("sampled").asBoolean()).isFalse();
        assertThat(node(o, "Alpha").get("pdfPage").asInt()).isPositive();
        assertThat(node(o, "Tiny").get("coverage").asString()).as("folded into the chapter").isEqualTo("FOLDED");
        assertThat(node(o, "Chapter B").get("coverage").asString()).isEqualTo("SUMMARIZED");
        assertThat(o.get("summarised").asInt()).isEqualTo(4);
        assertThat(o.get("gaps").asInt()).isZero();
        assertThat(o.get("nodes").toString()).as("the overview carries no section text").doesNotContain("paragraph number");
    }

    @Test
    void aBranchHasTheTextsOfTheSectionAndTheOnesBelowWithTheirPassages() throws Exception {
        UUID book = upload("Summaries " + System.nanoTime(), null);
        RetrievalLibrary.Seeded seeded = seed(book, 1);
        summarise(book);
        String chapter = seeded.sectionIds().get(1).toString();

        JsonNode all = json.readTree(mvc.perform(get("/api/books/" + book + "/summaries/sections/" + chapter))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        JsonNode own = json.readTree(mvc.perform(get("/api/books/" + book + "/summaries/sections/" + chapter
                + "?subtree=false")).andExpect(status().isOk()).andReturn().getResponse().getContentAsString());

        assertThat(all.get("items")).as("the chapter and its two leaves").hasSize(3);
        assertThat(all.get("items").get(0).get("sectionId").asString()).isEqualTo(chapter);
        assertThat(all.get("items").get(0).get("summary").get("level").asString()).isEqualTo("CHAPTER");
        assertThat(all.get("items").get(1).get("summary").get("text").asString()).isNotBlank();
        assertThat(all.get("items").get(1).get("summary").get("model").asString()).isNotBlank();
        assertThat(all.get("items").get(1).get("summary").get("supports")).isNotEmpty();
        assertThat(all.get("truncated").asBoolean()).isFalse();
        assertThat(own.get("items")).hasSize(1);
    }

    @Test
    void aSampledSummaryAndAGapAreMarkedAndTheStrayRowsOfAnOldTreeAreCountedNotShown() throws Exception {
        UUID book = upload("Summaries " + System.nanoTime(), null);
        RetrievalLibrary.Seeded seeded = seed(book, 1);
        summaryControls.emptyFor = "Beta";
        summarise(book);
        jdbc.update("UPDATE section_summary SET chunks_given = 1, chunks_total = 4 WHERE book_id = ? AND section_id = ?",
                book, seeded.sectionIds().get(2));
        // a summary of a section that is no longer in the tree, and an old one that opens with a remark
        jdbc.update("""
                INSERT INTO section_summary (id, book_id, level, top, section_id, ordinal, title, heading_path,
                    char_start, char_end, text_generation, summary, input_hash)
                SELECT gen_random_uuid(), book_id, 'LEAF', false, gen_random_uuid(), 99, 'Gone', 'Gone', 0, 1,
                    text_generation, 'Summary of the gone section.', 'x' FROM section_summary
                WHERE book_id = ? AND level = 'BOOK'""", book);
        jdbc.update("UPDATE section_summary SET summary = 'Based on the passages provided, Alpha is about alphas.' "
                + "WHERE book_id = ? AND section_id = ?", book, seeded.sectionIds().get(2));
        jdbc.update("""
                INSERT INTO summary_gap (book_id, section_id, level, title, heading_path, char_start, char_end,
                    text_generation, input_hash, attempts, reason)
                SELECT book_id, gen_random_uuid(), 'LEAF', 'Vanished', 'Vanished', 0, 10, text_generation, 'old', 0,
                    'no usable summary' FROM section_summary WHERE book_id = ? AND level = 'BOOK'""", book);

        JsonNode o = overview(book);

        assertThat(node(o, "Alpha").get("sampled").asBoolean()).isTrue();
        assertThat(node(o, "Alpha").get("chunksGiven").asInt()).isEqualTo(1);
        assertThat(node(o, "Alpha").get("chunksTotal").asInt()).isEqualTo(4);
        assertThat(node(o, "Beta").get("coverage").asString()).isEqualTo("GAP");
        assertThat(node(o, "Beta").get("gapReason").asString()).contains("no usable summary");
        assertThat(o.get("gaps").asInt()).isEqualTo(1);
        assertThat(o.get("unplacedSummaries").asInt()).isEqualTo(1);
        assertThat(o.get("strayGaps")).hasSize(1);
        assertThat(o.get("strayGaps").get(0).get("title").asString()).isEqualTo("Vanished");
        assertThat(o.get("nodes").toString()).doesNotContain("Gone");
        String alpha = json.readTree(mvc.perform(get("/api/books/" + book + "/summaries/sections/"
                + seeded.sectionIds().get(2) + "?subtree=false")).andReturn().getResponse().getContentAsString())
                .get("items").get(0).get("summary").get("text").asString();
        assertThat(alpha).doesNotStartWith("Based on");
        JsonNode beta = json.readTree(mvc.perform(get("/api/books/" + book + "/summaries/sections/"
                + seeded.sectionIds().get(3) + "?subtree=false")).andReturn().getResponse().getContentAsString());
        assertThat(beta.get("items").get(0).get("summary").isNull()).isTrue();
        assertThat(beta.get("items").get(0).get("gapReason").asString()).contains("no usable summary");
    }

    @Test
    void aSupportThatIsGoneIsLeftOutAndTheStageStatesAreExplained() throws Exception {
        UUID book = upload("Summaries " + System.nanoTime(), null);
        RetrievalLibrary.Seeded seeded = seed(book, 1);

        // the stage has not run yet
        jdbc.update("UPDATE processing_job SET status = 'PENDING', run_after = now() + interval '1 hour' WHERE book_id = ? "
                + "AND stage = 'SUMMARIZE'", book);
        assertThat(overview(book).get("state").asString()).isEqualTo("QUEUED");
        assertThat(overview(book).get("book").isNull()).isTrue();
        assertThat(node(overview(book), "Alpha").get("coverage").asString()).isEqualTo("NONE");

        summaryControls.fail = true;
        summarise(book);
        JsonNode failed = overview(book);
        assertThat(failed.get("state").asString()).isNotEqualTo("DONE");

        summaryControls.reset();
        summarise(book);
        jdbc.update("DELETE FROM chunk WHERE id = (SELECT supporting_chunk_ids[1] FROM section_summary WHERE book_id = ? "
                + "AND section_id = ?)", book, seeded.sectionIds().get(2));
        JsonNode branch = json.readTree(mvc.perform(get("/api/books/" + book + "/summaries/sections/"
                + seeded.sectionIds().get(2) + "?subtree=false")).andExpect(status().isOk()).andReturn().getResponse()
                .getContentAsString());
        assertThat(branch.get("items").get(0).get("summary").get("text").asString()).isNotBlank();

        jdbc.update("DELETE FROM processing_job WHERE book_id = ? AND stage = 'SUMMARIZE'", book);
        assertThat(overview(book).get("state").asString()).isEqualTo("NOT_RUN");
    }

    @Test
    void rowsOfAnOlderTextGenerationAreNotShown() throws Exception {
        UUID book = upload("Summaries " + System.nanoTime(), null);
        RetrievalLibrary.Seeded seeded = seed(book, 1);
        summaryControls.emptyFor = "Beta";
        summarise(book);
        jdbc.update("UPDATE section_summary SET text_generation = 0 WHERE book_id = ? AND section_id = ?", book,
                seeded.sectionIds().get(5));
        jdbc.update("UPDATE section_summary SET text_generation = 0 WHERE book_id = ? AND level = 'BOOK'", book);
        jdbc.update("UPDATE summary_gap SET text_generation = 0 WHERE book_id = ?", book);

        JsonNode o = overview(book);

        assertThat(node(o, "Chapter B").get("coverage").asString()).isEqualTo("NONE");
        assertThat(node(o, "Beta").get("coverage").asString()).as("its gap row is of the older text, so it is read as folded").isEqualTo("FOLDED");
        assertThat(o.get("book").isNull()).isTrue();
        assertThat(o.get("summarised").asInt()).isEqualTo(2);
        assertThat(o.get("gaps").asInt()).isZero();
        JsonNode branch = json.readTree(mvc.perform(get("/api/books/" + book + "/summaries/sections/"
                + seeded.sectionIds().get(5) + "?subtree=false")).andReturn().getResponse().getContentAsString());
        assertThat(branch.get("items")).isEmpty();
    }

    @Test
    void aFailedStageGivesItsErrorAndABatchWaitIsMarkedSlow() throws Exception {
        UUID book = upload("Summaries " + System.nanoTime(), null);
        seed(book, 1);
        jdbc.update("UPDATE processing_job SET status = 'FAILED', error = 'The vendor refused the key' WHERE book_id = ? "
                + "AND stage = 'SUMMARIZE'", book);

        JsonNode failed = overview(book);

        assertThat(failed.get("state").asString()).isEqualTo("FAILED");
        assertThat(failed.get("detail").asString()).isEqualTo("The vendor refused the key");
        assertThat(failed.get("waiting").asBoolean()).isFalse();

        jdbc.update("UPDATE processing_job SET status = 'AWAITING_BATCH', error = NULL WHERE book_id = ? AND stage = "
                + "'SUMMARIZE'", book);
        JsonNode awaiting = overview(book);

        assertThat(awaiting.get("state").asString()).isEqualTo("RUNNING");
        assertThat(awaiting.get("waiting").asBoolean()).isTrue();
        assertThat(awaiting.get("detail").asString()).contains("batch");
        assertThat(node(awaiting, "Alpha").get("pdfPageEnd").asInt()).isGreaterThanOrEqualTo(
                node(awaiting, "Alpha").get("pdfPage").asInt());
    }

    @Test
    void aBookWithNothingToSummariseSaysWhy() throws Exception {
        UUID book = upload("Tiny " + System.nanoTime(), null);
        Library().seed(book, 1, false, true, List.of(sec("Only", Kind.CHAPTER, -1, "Short text.")));

        summarise(book);
        JsonNode o = overview(book);

        assertThat(o.get("state").asString()).isEqualTo("SKIPPED");
        assertThat(o.get("detail").asString()).contains("enough text");
        assertThat(o.get("book").isNull()).isTrue();
        assertThat(node(o, "Only").get("coverage").asString()).isEqualTo("NONE");
    }

    @Test
    void unknownBookAndUnknownSectionAre404() throws Exception {
        UUID book = upload("Summaries " + System.nanoTime(), null);
        seed(book, 1);

        mvc.perform(get("/api/books/" + UUID.randomUUID() + "/summaries")).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("BOOK_NOT_FOUND"));
        mvc.perform(get("/api/books/" + UUID.randomUUID() + "/summaries/sections/" + UUID.randomUUID()))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("BOOK_NOT_FOUND"));
        mvc.perform(get("/api/books/" + book + "/summaries/sections/" + UUID.randomUUID()))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("SECTION_NOT_FOUND"));
    }

    /**
     * About a 2,000-page book: 100 chapters of 6 leaves each, every chapter and leaf with a summary of about 1,300
     * characters. The overview does not grow with the text and a branch is one chapter.
     */
    @Test
    void theAnswersStayBoundedOnALargeBook() throws Exception {
        UUID book = upload("Large " + System.nanoTime(), null);
        List<RetrievalLibrary.Sec> sections = new ArrayList<>();
        for (int c = 0; c < 100; c++) {
            int chapter = sections.size();
            sections.add(sec("Chapter " + c, Kind.CHAPTER, -1));
            for (int l = 0; l < 6; l++) {
                sections.add(sec("Section " + c + "." + l, Kind.SECTION, chapter, "First passage " + c + " " + l,
                        "Second passage " + c + " " + l, "Third passage " + c + " " + l));
            }
        }
        RetrievalLibrary.Seeded seeded = Library().seed(book, 1, false, true, sections);
        String summary = "word ".repeat(260).strip();
        for (int i = 0; i < sections.size(); i++) {
            long[] range = seeded.sectionRanges().get(i);
            List<UUID> chunks = new ArrayList<>();
            for (int k = 0; k < seeded.chunkIds().size(); k++) {
                if (seeded.chunkSections().get(k) == i) {
                    chunks.add(seeded.chunkIds().get(k));
                }
            }
            String array = "{" + String.join(",", chunks.stream().map(UUID::toString).toList()) + "}";
            jdbc.update("""
                    INSERT INTO section_summary (id, book_id, level, top, section_id, ordinal, title, heading_path,
                        char_start, char_end, text_generation, summary, supporting_chunk_ids, chunks_given, chunks_total,
                        input_hash, model)
                    VALUES (gen_random_uuid(), ?, ?, ?, ?, ?, ?, ?, ?, ?, 1, ?, CAST(? AS uuid[]), ?, ?, ?, 'claude-haiku-5-5')""",
                    book, sections.get(i).kind() == Kind.CHAPTER ? "CHAPTER" : "LEAF", sections.get(i).kind() == Kind.CHAPTER,
                    seeded.sectionIds().get(i), i, sections.get(i).title(), sections.get(i).title(), range[0], range[1],
                    summary, array, chunks.size(), chunks.size(), "h" + i);
        }
        jdbc.update("""
                INSERT INTO section_summary (id, book_id, level, top, title, heading_path, text_generation, summary,
                    input_hash, model) VALUES (gen_random_uuid(), ?, 'BOOK', false, 'Large', 'Large', 1, ?, 'book',
                    'claude-sonnet-5-5')""", book, summary);

        byte[] overviewBytes = mvc.perform(get("/api/books/" + book + "/summaries")).andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsByteArray();
        byte[] branchBytes = mvc.perform(get("/api/books/" + book + "/summaries/sections/" + seeded.sectionIds().get(0)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();

        System.out.println("SUMMARIES-SIZE overview=" + overviewBytes.length + " bytes for " + sections.size()
                + " sections; branch of one chapter=" + branchBytes.length + " bytes");
        JsonNode o = json.readTree(new String(overviewBytes, StandardCharsets.UTF_8));
        assertThat(o.get("nodes")).hasSize(sections.size());
        assertThat(overviewBytes.length).isLessThan(400_000);
        assertThat(branchBytes.length).isLessThan(60_000);
    }
}
